// ScannedByKey.kt - a Nostr app's sign-in code that the KEY scanned itself
// (firmware issue #183, KEY 11js, 1 Jan 2027). In Bluetooth mode the KEY has
// no relay, so after the owner's ENTER the phone finishes it: it asks
// BUNKER_SCANNED (0x62) for the app's name, client key, bunker key and relays,
// collects the KEY's answer with 0x3C and publishes it on those relays, keeps
// the relays so the relay service listens there, and turns "Sign for other
// apps" on if it was off, saying so.
//
// When it asks: when a nudge says so (bit3 of its third byte), once after each
// connect, when Favilla comes to the front, and for a couple of minutes after
// the link drops while Favilla is in front (the KEY's scan stops Bluetooth, and
// its screen says "Now open Favilla").
//
// A TEST (Parked.SIGN_FOR_OTHER_APPS). NOT RUN ON A PHONE YET.
package io.favillakey.app

import android.content.Context
import io.favillakey.protocol.AppChannel
import io.favillakey.protocol.Bunker
import io.favillakey.protocol.KeyFailure
import io.favillakey.protocol.SignIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

object ScannedByKey {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val one = Mutex()
    @Volatile private var lastAsk = 0L
    @Volatile private var inFront = false
    private var watch: Job? = null
    /** The answers already carried, by client and bunker key: the KEY gives the same answer for 5 minutes. */
    private val done = HashSet<String>()

    /** The last few replies other polls collected from the KEY, for two minutes, in memory only: if one of
     *  them was the scanned app's answer (a poll got in before 0x62 was answered), it is published on that
     *  app's relays too. */
    private val recent = ArrayDeque<Pair<Long, String>>()
    fun note(message: String) {
        if (!Parked.SIGN_FOR_OTHER_APPS) return
        synchronized(recent) {
            val now = System.currentTimeMillis()
            while (recent.isNotEmpty() && (recent.size >= 8 || now - recent.first().first > 120_000)) recent.removeFirst()
            recent.addLast(now to message)
        }
    }

    private fun offered() = Parked.SIGN_FOR_OTHER_APPS && Store.isPaired && Store.nostrRoute == "bluetooth" && !Store.pairingActive

    /** Favilla came to the front, or left it. In front, a dropped link is dialled again for a while. */
    fun front(ctx: Context, yes: Boolean) {
        inFront = yes
        watch?.cancel(); watch = null
        if (!yes || !offered()) return
        val app = ctx.applicationContext
        ask(app, "Favilla opened")
        watch = scope.launch {
            while (inFront) {
                delay(8000)
                // The KEY's scan stops Bluetooth; it waits 2 minutes for the phone to come back.
                if (NostrLink.droppedAgo() < 150_000 && !NostrLink.isUp) ask(app, "the link dropped")
            }
        }
    }

    /** Ask the KEY whether it scanned a code. Quiet when there is nothing, or the KEY is not there. */
    fun ask(ctx: Context, why: String) {
        if (!offered()) return
        val now = System.currentTimeMillis()
        if (why != "nudge" && now - lastAsk < 6000) return
        lastAsk = now
        val app = ctx.applicationContext
        scope.launch {
            one.withLock {
                try { run(app, why) }
                catch (e: KeyFailure) { /* the KEY is not in NOSTR over Bluetooth, locked or out of reach: nothing to finish */ }
                catch (e: Exception) { KeyClient.log("scanned by the KEY: ${e.javaClass.simpleName}") }
            }
        }
    }

    private suspend fun run(ctx: Context, why: String) {
        val caller: suspend (Int, ByteArray) -> AppChannel.Answer = { cmd, body -> NostrLink.request(ctx, cmd, body) }
        val got = SignIn.scanned(caller) ?: return
        val key = got.client + "|" + got.bunkerKey
        if (!synchronized(done) { done.add(key) }) return
        KeyClient.log("scanned by the KEY: an app to finish ($why), ${got.relays.size} relay(s)")
        // Where its answer goes, and where it will ask from: kept for as long as the app is paired.
        Store.signInRelays = SignIn.withRelays(Store.signInRelays, got.client, got.relays)
        val wasOff = !Signer.on || !Store.bunkerOn
        if (!Signer.on) Signer.setOn(ctx, true)
        // The KEY's answer: in its outbox, collected with 0x3C. Anything else there goes where it would have.
        var published = 0
        var found = false
        val early = synchronized(recent) { recent.map { it.second } }.filter { SignIn.isAnswer(it, got.bunkerKey, got.client) }
        if (early.isNotEmpty()) { found = true; published += BunkerService.publishTo(early, got.relays) }
        for (i in 0 until if (found) 1 else 16) {
            val p = caller(AppChannel.C_NIP46_POLL, ByteArray(0))
            val replies = (if (p.rsp == AppChannel.R_NIP46) Bunker.decodeReplies(p.body) else null) ?: break
            for (m in replies.messages) {
                if (SignIn.isAnswer(m, got.bunkerKey, got.client)) { found = true; published += BunkerService.publishTo(listOf(m), got.relays) }
                else BunkerService.stray(m)
            }
            if (found && !replies.more) break
            delay(500)
        }
        // From now the app's requests come by relay: the relay service carries them to the KEY.
        if (!Store.bunkerOn) BunkerService.start(ctx) else BunkerService.refresh()
        KeyClient.log("scanned by the KEY: " + (if (!found) "no answer in the KEY's outbox" else if (published > 0) "the answer is with the app's relays" else "no relay took the answer"))
        if (!found) synchronized(done) { done.remove(key) }         // ask again at the next chance
        withContext(Dispatchers.Main) { SignInRun.scannedByKey(got.name, found, published > 0, wasOff) }
    }
}
