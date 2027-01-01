// BunkerLinkWork.kt - making a bunker:// link for another Nostr app (firmware issue #189): the part that
// needs Android. Used by the Autofill sheet (the link goes into the box) and by Settings (COPY, for a
// box Autofill cannot recognise). The bytes and rules are protocol/.../BunkerLink.kt.
//
// The link holds the secret: it is returned to the caller and never logged or stored here.
// NOT RUN ON A PHONE OR AGAINST A KEY YET.
package io.favillakey.app

import android.content.Context
import io.favillakey.protocol.BunkerLink
import io.favillakey.protocol.KeyFailure
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.TimeUnit

object BunkerLinkWork {
    private val http = OkHttpClient.Builder().connectTimeout(4, TimeUnit.SECONDS).build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var askedAt = 0L

    // ---- which relays answer

    private fun stored(): Map<String, BunkerLink.RelayCheck> = try {
        val j = JSONObject(Store.relayChecks.ifEmpty { "{}" })
        j.keys().asSequence().associateWith { k ->
            val o = j.getJSONObject(k)
            BunkerLink.RelayCheck(if (o.has("ms")) o.getInt("ms") else null, o.optLong("at"), o.optString("why"))
        }
    } catch (e: Exception) { emptyMap() }

    private fun store(m: Map<String, BunkerLink.RelayCheck>) {
        val j = JSONObject()
        for ((k, c) in m) j.put(k, JSONObject().apply { c.ms?.let { put("ms", it) }; put("at", c.at); if (c.why.isNotEmpty()) put("why", c.why) })
        Store.relayChecks = j.toString()
    }

    /** One relay: a subscription that matches nothing, timed to its end (EOSE). */
    private suspend fun check(relay: String, ms: Long = 4000): BunkerLink.RelayCheck {
        val t0 = System.currentTimeMillis()
        val done = kotlinx.coroutines.CompletableDeferred<BunkerLink.RelayCheck>()
        fun now() = System.currentTimeMillis() / 1000
        val ws = try {
            http.newWebSocket(Request.Builder().url(relay).build(), object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) { webSocket.send("""["REQ","fvcheck",{"kinds":[24133],"limit":0}]""") }
                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (text.startsWith("[\"EOSE\"")) done.complete(BunkerLink.RelayCheck((System.currentTimeMillis() - t0).toInt(), now()))
                }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    done.complete(BunkerLink.RelayCheck(null, now(), t.javaClass.simpleName))
                }
            })
        } catch (e: Exception) { return BunkerLink.RelayCheck(null, now(), "not an address") }
        val got = withTimeoutOrNull(ms) { done.await() }
        ws.cancel()
        return got ?: BunkerLink.RelayCheck(null, now(), "no answer in ${ms / 1000} s")
    }

    /** Ask every relay at once and keep the answers. Returns them for the log. */
    suspend fun checkAll(relays: List<String>): Map<String, BunkerLink.RelayCheck> = coroutineScope {
        val found = relays.distinct().map { r -> async { r to check(r) } }.awaitAll().toMap()
        store(stored().filterKeys { it in relays } + found)
        found
    }

    /** From the main app, an hour apart at most: so a link made later names relays that answer. */
    fun checkInBackground(relays: List<String>) {
        val now = System.currentTimeMillis()
        if (relays.isEmpty() || now - askedAt < 3_600_000) return
        askedAt = now
        scope.launch { KeyClient.log("relays: " + BunkerLink.checkLine(checkAll(relays))) }
    }

    // ---- the link

    class Link(val url: String, val heard: Boolean)

    /** One session in the NOSTR life from BUNKER_INFO to BUNKER_MINT_RESULT (a disconnect wipes the held
     *  link), the relays asked meanwhile, then the relay service listening for the link's new bunker key
     *  before the link is handed back. `heard` false: the caller says "Open Favilla, then press Continue". */
    suspend fun make(ctx: Context, name: String, onLine: (String) -> Unit): Link = coroutineScope {
        val words = BunkerLink.Words
        if (!Parked.SIGN_FOR_OTHER_APPS || !Store.bunkerOn) throw KeyFailure(words.TURN_ON)
        val known = BunkerService.relays
        val checking = async { if (known.isEmpty()) emptyMap() else checkAll(known) }
        val made = try {
            KeyClient.session(ctx) { ch, hello ->
                if (!hello.isNostr) throw KeyFailure(words.NOT_NOSTR)
                onLine(words.PRESS)
                BunkerLink.mint({ cmd, body -> ch.request(cmd, body, timeoutMs = 6000) }, BunkerLink.label(name)) { shown ->
                    onLine(if (shown) words.PRESS else words.PRESS_MENU)
                }
            }
        } catch (e: Exception) { checking.cancel(); throw e }
        onLine(words.LISTENING)
        var found = checking.await()
        val unasked = made.info.relays.filter { it !in found }
        if (unasked.isNotEmpty()) found = found + checkAll(unasked)
        KeyClient.log("sign-in link: relays: " + BunkerLink.checkLine(found))
        // The best three that answer. Never none: with nothing answering, the KEY's first three go in.
        val chosen = BunkerLink.pick(made.info.relays, stored())
        val url = BunkerLink.url(made.bunkerKey, chosen, made.secret) ?: throw KeyFailure("The KEY's link couldn't be put together. Try again.")
        KeyClient.log("sign-in link: allowed on the KEY; in the link: " + chosen.joinToString(", ") { it.removePrefix("wss://") })
        // Listen before the link leaves this function, on every relay of the KEY's (not only the three).
        val info = if (made.bunkerKey in made.info.all) made.info else made.info.copy(keys = (made.info.keys ?: emptyList()) + made.bunkerKey)
        if (!BunkerService.running) { BunkerService.start(ctx); for (i in 0 until 20) { if (BunkerService.running) break; delay(100) } }
        val heard = BunkerService.listenFor(info)
        KeyClient.log("sign-in link: " + if (heard) "listening for the link's key before it is handed over" else "could not confirm listening")
        Link(url, heard)
    }
}
