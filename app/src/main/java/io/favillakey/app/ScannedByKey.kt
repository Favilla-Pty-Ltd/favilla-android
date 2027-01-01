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
// The order of work (the bench of 1 Jan 2027: the other app sends its first
// request the moment it has the answer, and nobody was listening): listen on the
// app's relays for its new bunker key, with the subscriptions up; only then
// publish the KEY's answer, on every relay named. The page says "Signed in"
// only once the app has asked the KEY something.
//
// A TEST (Parked.SIGN_FOR_OTHER_APPS).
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
        // A result from more than a minute ago is not what the owner came for: the page goes.
        SignInRun.closeIfStale(60_000)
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
        val wasOff = !Signer.on || !Store.bunkerOn
        suspend fun show(stage: SignInRun.Stage) = withContext(Dispatchers.Main) { SignInRun.scannedByKey(got.name, stage, wasOff) }
        show(SignInRun.Stage.Sending)                       // the newest scan is the one on screen
        // Where its answer goes, and where it will ask from: kept for as long as the app is paired.
        Store.signInRelays = SignIn.withRelays(Store.signInRelays, got.client, got.relays)
        if (!Signer.on) Signer.setOn(ctx, true)
        // Listen before answering: subscribed on its relays for the new bunker key before anything is sent.
        BunkerService.hold(got.client, got.bunkerKey, got.relays)
        // The KEY's answer: in its outbox, collected with 0x3C, asked for 20 s (a failed poll does not end
        // it). Anything else there goes where it would have. A poll that got in first may hold it already.
        val answer = synchronized(recent) { recent.map { it.second } }.firstOrNull { SignIn.isAnswer(it, got.bunkerKey, got.client) }
            ?: SignIn.collect(caller, got.bunkerKey, got.client) { BunkerService.stray(it) }
        if (answer == null) {
            KeyClient.log("scanned by the KEY: no answer in the KEY's outbox in 20 s")
            synchronized(done) { done.remove(key) }         // ask again at the next chance
            BunkerService.endHold()
            show(SignInRun.Stage.NotCollected)
            return
        }
        // From now the app's requests come by relay: the relay service (a foreground service, so it
        // carries on behind other apps) takes what the held sockets hear to the KEY.
        if (!Store.bunkerOn) BunkerService.start(ctx)
        val up = BunkerService.heldReady(got.relays)
        KeyClient.log("sign-in: listening for the new app on $up of its ${got.relays.size} relay(s) before the answer goes")
        // To every relay the code named: the first OK must not cancel the others.
        val taken = BunkerService.publishTo(listOf(answer), got.relays, all = true)
        KeyClient.log("scanned by the KEY: " + if (taken > 0) "the answer is with the app's relays" else "no relay took the answer")
        if (taken == 0) { BunkerService.endHold(); show(SignInRun.Stage.NotTaken); return }
        show(SignInRun.Stage.Waiting)
        // "Signed in" only once the app has asked the KEY something.
        val asked = BunkerService.firstAsk(SignIn.Words.PATIENCE_MS)
        KeyClient.log("scanned by the KEY: " + if (asked) "the app has asked its first question" else "the app has not asked anything in 25 s")
        show(if (asked) SignInRun.Stage.SignedIn else SignInRun.Stage.Silent)
    }
}
