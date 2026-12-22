// BrowserLinkApp.kt - one run of the browser link (firmware issue #136, 21 Dec
// 2026; the KEY's docs/BROWSER_LINK.md). Twin of the iPhone app's
// App/BrowserLink/BrowserLinkJob.swift. The bytes are :protocol's BrowserLink,
// held to the extension's vectors.
//
// The owner scans the QR the browser extension shows. This phone says hello to
// the browser (so its popup shows the same six digits), asks the KEY with the
// commands it already has (GEN_PW, PW_SAVE, FILL), and sends the result back
// over the relays the QR names, encrypted to the browser's one-time key.
//
// Nothing is kept: the session's key and the password live in this object's
// memory for the run and are dropped with it. No clipboard, no log line, no
// file. The only thing this phone remembers is the list of paired browsers (a
// public key, a name, a date).
package io.favillakey.app

import android.content.Context
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.favillakey.protocol.BrowserLink
import io.favillakey.protocol.BrowserLinkKey
import io.favillakey.protocol.KeyFailure
import io.favillakey.protocol.LinkEvent
import io.favillakey.protocol.hex
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import java.util.concurrent.TimeUnit

/** The browsers this phone has paired. A lost list only means pairing again. */
object BrowserStore {
    var browsers by mutableStateOf<List<BrowserLink.Browser>>(emptyList())
        private set
    private var loaded = false

    val sample = listOf(
        BrowserLink.Browser("79be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798", "Chrome on Windows", 1_797_800_000),
        BrowserLink.Browser("11".repeat(32), "Firefox on Linux", 1_797_100_000),
    )

    fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        if (Demo.mode != null) { browsers = sample; return }
        Store.init(ctx)
        browsers = BrowserLink.browsers(Store.pairedBrowsers)
    }
    private fun save() { if (Demo.mode == null) Store.pairedBrowsers = BrowserLink.browsersText(browsers) }

    fun pair(f: BrowserLink.Fields) {
        val key = f.b.hex()
        browsers = listOf(BrowserLink.Browser(key, f.name.ifEmpty { "A browser" }, System.currentTimeMillis() / 1000)) + browsers.filter { it.key != key }
        save()
        KeyClient.log("browser link: a browser was paired (${browsers.size} in all)")
    }
    fun forget(b: BrowserLink.Browser) { browsers = browsers.filter { it.key != b.key }; save() }
}

class BrowserLinkJob(private val ctx: Context, private val scope: CoroutineScope, val fields: BrowserLink.Fields,
                     val trust: BrowserLink.Trust, private val session: BrowserLink.Session = BrowserLink.Session(fields)) {
    sealed class Phase {
        object Pairing : Phase()                       // an unpaired browser: waiting for the owner's answer
        object Connecting : Phase()                    // reaching the KEY
        class OnKey(val ask: String) : Phase()         // the KEY is asking: what to do on it
        object Sending : Phase()                       // the result is on its way to the browser
        object Sent : Phase()                          // a relay took it; waiting for the browser to say it filled
        class Filled(val boxes: Int) : Phase()         // the browser said so
        object NotHeard : Phase()                      // sent, but the browser did not say it filled in time
        class Failed(val why: String) : Phase()        // it did not happen; the browser was told why if it could be
        // Page by page (op 4, firmware issue #145):
        class Waiting(val note: String) : Phase()      // nothing is asked now: waiting for the browser's next page. `note`: what came of the last one
        class Ended(val why: String) : Phase()         // the session is over: the browser finished, the owner stopped it, or its five minutes ran out
    }

    /** Op 4: the phone's side of the page-by-page session. null for ops 1 to 3. */
    private val pages: BrowserLink.Pages? = if (fields.op == BrowserLink.OP_PAGES) BrowserLink.Pages(fields) else null
    val paged: Boolean get() = pages != null
    /** Op 4: what the page being answered asked for ("user", "login", ...), and how many pages were answered. */
    /** It ended well, or the owner stopped it: the page closes by itself after a moment (the owner, 22 Dec
     *  2026). A failure, or the five minutes running out, stays until it is read. */
    var autoClose by mutableStateOf(false)
    var asking by mutableStateOf<String?>(null)
    var answered by mutableStateOf(0)
    private val asks = Channel<BrowserLink.Ask>(Channel.UNLIMITED)
    private var loop: Job? = null

    var phase by mutableStateOf<Phase>(if (trust == BrowserLink.Trust.KNOWN) Phase.Connecting else Phase.Pairing)
    /** The hello reached a relay, so the browser's popup can show the code. null: not known yet. */
    var helloTook by mutableStateOf<Boolean?>(null)
    val code: String = pages?.code ?: session.code
    val op: Int get() = fields.op
    private val sockets = ArrayList<WebSocket>()
    private val seen = HashSet<String>()
    @Volatile private var closed = false
    private fun now(): Long = System.currentTimeMillis() / 1000

    // ---- the relays

    private suspend fun publish(ev: LinkEvent): Int = coroutineScope {
        val frame = "[\"EVENT\"," + ev.json + "]"
        fields.relayUrls.map { r -> async(Dispatchers.IO) { try { VaultRelay.publish(r, frame, 8000)?.first == true } catch (e: Exception) { false } } }.awaitAll().count { it }
    }

    /** One line to every relay in the QR, asking for messages to this session's key: the browser's "done". */
    private fun listen() { for (r in fields.relayUrls) dial(r) }
    private fun dial(r: String) {
        if (closed) return
        val req = "[\"REQ\",\"bl\"," + (pages?.filter() ?: session.filter()) + "]"
        val ws = try {
            client.newWebSocket(Request.Builder().url(r).build(), object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) { webSocket.send(req) }
                override fun onMessage(webSocket: WebSocket, text: String) { frame(text) }
                // A page-by-page session listens for minutes: a line that drops is dialled again while it lasts.
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { again(webSocket, r) }
                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { again(webSocket, r) }
            })
        } catch (e: Exception) { null }
        if (ws != null) synchronized(sockets) { sockets.add(ws) }
    }
    private fun again(ws: WebSocket, r: String) {
        synchronized(sockets) { sockets.remove(ws) }
        if (pages == null || closed || now() > fields.t + BrowserLink.SESSION_TTL) return
        scope.launch { delay(2000); dial(r) }
    }
    private fun frame(s: String) {
        if (closed) return
        val ev = try {
            val j = JSONArray(s)
            if (j.length() < 3 || j.optString(0) != "EVENT") return
            LinkEvent.fromJson(j.getJSONObject(2).toString()) ?: return
        } catch (e: Exception) { return }
        synchronized(seen) { if (!seen.add(ev.id)) return }
        if (pages != null) { pageStep(synchronized(pages) { pages.feed(ev, now()) } ?: return); return }
        val n = synchronized(session) { session.done(ev, now()) } ?: return     // anything but this browser's done is ignored without a word
        scope.launch { phase = Phase.Filled(n); if (n > 0) autoClose = true; stopListening() }
    }
    private fun stopListening() {
        synchronized(sockets) { for (s in sockets) s.cancel(); sockets.clear() }
    }

    // ---- the run

    /** Straight after a good scan: the hello, so the popup shows the code. Then the KEY, unless the browser is not paired yet. */
    fun start() {
        if (Demo.mode != null) return
        listen()
        scope.launch {
            val ev = pages?.hello(phoneName(), now()) ?: session.hello(phoneName(), now())
            helloTook = ev != null && publish(ev) > 0
            if (helloTook == false && phase !is Phase.Pairing && phase !is Phase.Failed) {
                // The KEY has not been asked to save anything the browser could not then be told about.
                KeyClient.log("browser link: no relay took the hello")
            }
        }
        if (trust == BrowserLink.Trust.KNOWN) go()
    }

    private fun go() { if (pages != null) loop = scope.launch { pagesRun() } else scope.launch { run() } }

    /** The owner says this is their browser: remember it, then go on. */
    fun pairAndGo() {
        if (phase !is Phase.Pairing) return
        BrowserStore.pair(fields)
        phase = Phase.Connecting
        go()
    }

    /** The owner says no: the browser is told, nothing is asked of the KEY. */
    fun refuse() {
        if (phase !is Phase.Pairing) return
        phase = Phase.Failed("Stopped. Nothing was asked of the KEY and nothing was sent.")
        if (pages != null) { scope.launch { sendEnd(); close() }; return }
        scope.launch { answer(BrowserLink.failedBody("declined")); close() }
    }

    // ---- page by page (op 4, firmware issue #145): one scan, then one ENTER on the KEY for each page

    /** One step from the browser, already checked by Pages (its key, its time, once, in order). */
    private fun pageStep(step: BrowserLink.Pages.Step) {
        when (step) {
            is BrowserLink.Pages.Step.Asked -> asks.trySend(step.ask)      // answered once the owner has passed the pairing page
            is BrowserLink.Pages.Step.Done -> scope.launch {
                if (!closed && phase is Phase.Waiting) phase = Phase.Waiting(
                    if (step.filled == 0) "The browser got the answer but found no box to fill on the page."
                    else "The browser filled ${step.filled} box${if (step.filled == 1) "" else "es"} on the page.")
            }
            is BrowserLink.Pages.Step.End -> scope.launch { if (!closed) { phase = Phase.Ended("The browser has finished. Nothing is kept on this phone or in the browser."); autoClose = true; close() } }
        }
    }

    /** The owner's Stop: the browser is told, and nothing after it counts. */
    fun stop() {
        if (pages == null || closed) return
        phase = Phase.Ended("Stopped. The browser was told, and nothing more will be sent.")
        autoClose = true
        scope.launch { sendEnd(); close() }
    }

    private suspend fun sendEnd() {
        val ev = pages?.let { synchronized(it) { it.end(now()) } } ?: return
        publish(ev)
    }

    /** Nothing is asked of the KEY before the browser asks. The KEY's link is opened at the first ask and
     *  kept up between asks, so the next page is quick; it is given back at `end`, at Stop, or five minutes
     *  after the QR was made. An ask that fails is answered with its reason and the session stays open. */
    private suspend fun pagesRun() {
        val p = pages ?: return
        for (i in 0 until 100) { if (helloTook != null) break; delay(100) }
        if (helloTook == false) {
            phase = Phase.Failed("None of the QR's relays could be reached, so the browser cannot be answered. Nothing was asked of the KEY. Check this phone's internet, then make a new QR in the browser.")
            close(); return
        }
        phase = Phase.Waiting("")
        scope.launch {
            delay(maxOf(0L, (fields.t + BrowserLink.SESSION_TTL - now()) * 1000))
            if (!closed) { phase = Phase.Ended("The browser stops listening five minutes after it makes a QR, and that time is up. Make a new QR to go on."); sendEnd(); close() }
        }
        var pending: BrowserLink.Ask? = null
        while (!closed) {
            val first = pending ?: asks.receiveCatching().getOrNull() ?: return
            pending = null
            var fresh = true                 // nothing has been answered on this link yet
            try {
                KeyClient.session(ctx) { ch, hello ->
                    var ask: BrowserLink.Ask? = first
                    while (ask != null && !closed) {
                        val a = ask
                        asking = a.what
                        phase = Phase.OnKey("Reaching your KEY for this page.")
                        var leave = false
                        val body: String; val note: String
                        try {
                            body = BrowserLinkKey.page(ch, hello.life, fields, a) { say -> if (!closed) phase = Phase.OnKey(say) }
                            note = ""
                        } catch (e: BrowserLinkKey.Stop) {
                            // The KEY's mode or lock may change before the next page: ask it afresh then.
                            leave = e.reason == "locked" || e.reason == "not-vault" || e.reason == "busy"
                            sendGot(a, BrowserLink.gotFailed(a.i, e.reason), e.text); ask = if (leave) null else asks.receiveCatching().getOrNull(); fresh = false
                            continue
                        } catch (e: KeyFailure) {
                            // A link that went quiet between pages: the same ask once more on a new link.
                            if (!fresh) { pending = a; return@session }
                            sendGot(a, BrowserLink.gotFailed(a.i, "error"), e.text); return@session
                        }
                        sendGot(a, body, note)
                        fresh = false
                        ask = asks.receiveCatching().getOrNull()
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                // The KEY could not be reached at all: this page is answered with the reason, the session stays open.
                val text = (e as? KeyFailure)?.text ?: "Something went wrong talking to the KEY (${e.javaClass.simpleName})."
                if (synchronized(p) { p.waiting?.i } == first.i) sendGot(first, BrowserLink.gotFailed(first.i, "error"), text)
            }
        }
    }

    /** One page's answer to the browser. `failed` is the sentence for the phone when it did not happen. */
    private suspend fun sendGot(a: BrowserLink.Ask, body: String, failed: String) {
        val p = pages ?: return
        val ev = synchronized(p) { p.got(a.i, body, now()) }
        val took = ev != null && publish(ev) > 0
        if (closed) return
        asking = null
        if (failed.isEmpty() && took) answered += 1
        phase = Phase.Waiting(when {
            failed.isNotEmpty() -> "$failed The browser was told."
            !took -> "The KEY answered, but no relay took the answer, so the browser has nothing to fill. Check this phone's internet."
            else -> "Sent to the browser, encrypted for it alone."
        })
    }

    private suspend fun run() {
        if (closed) return
        if (now() > fields.t + BrowserLink.SESSION_TTL) { phase = Phase.Failed("The browser has stopped waiting for this QR. Make a new one in the browser and scan it."); close(); return }
        // No relay, no way to tell the browser: stop before the KEY is asked to change anything.
        for (i in 0 until 100) { if (helloTook != null) break; delay(100) }
        if (helloTook == false) {
            phase = Phase.Failed("None of the QR's relays could be reached, so the browser cannot be answered. Nothing was asked of the KEY. Check this phone's internet, then make a new QR in the browser.")
            close(); return
        }
        val body: String = try {
            KeyClient.session(ctx) { ch, hello ->
                BrowserLinkKey.run(ch, hello.life, fields) { ask -> scope.launch { if (!closed) phase = Phase.OnKey(ask) } }
            }
        } catch (e: BrowserLinkKey.Stop) {
            fail(e.reason, e.text); return
        } catch (e: NotPaired) {
            fail("error", e.text); return
        } catch (e: KeyFailure) {
            fail("error", e.text); return
        } catch (e: Exception) {
            KeyClient.log("browser link: ${e.javaClass.simpleName}")
            fail("error", "Something went wrong talking to the KEY (${e.javaClass.simpleName})."); return
        }
        if (closed) return
        phase = Phase.Sending
        if (answer(body)) {
            phase = Phase.Sent
            // The browser answers within a second or two of filling. Wait a while, then say plainly that it did not.
            delay(45_000)
            if (phase is Phase.Sent) { phase = Phase.NotHeard; stopListening() }
        } else {
            phase = Phase.Failed(
                if (op == BrowserLink.OP_FILL) "No relay took the answer, so the browser has nothing to fill. Nothing was changed on the KEY. Check this phone's internet and scan a new QR."
                else "The KEY saved the new password, but no relay took the answer, so the browser has nothing to fill. The password is on the KEY: scan a new QR and choose Sign in to send it.")
            close()
        }
    }

    private suspend fun fail(reason: String, text: String) {
        phase = Phase.Failed(text)
        answer(BrowserLink.failedBody(reason))
        close()
    }

    /** The one result of the session, to every relay in the QR. true when one took it. */
    private suspend fun answer(body: String): Boolean {
        val ev = synchronized(session) { session.result(body, now()) } ?: return false
        return publish(ev) > 0
    }

    fun close() { closed = true; asks.close(); loop?.cancel(); stopListening() }

    companion object {
        private val client = OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS).pingInterval(20, TimeUnit.SECONDS).build()
        fun phoneName(): String = BrowserLink.phoneName(Build.MODEL ?: "").ifEmpty { "Android phone" }

        /** Why a QR was not taken, in a sentence the owner can act on. */
        fun words(why: String): String = when (why) {
            "not a link QR" -> "That is not a Favilla browser QR. On the computer, open the Favilla button in the browser's toolbar and choose Sign up with my KEY, then scan the QR it shows."
            "expired" -> "That QR has run out: it lasts 2 minutes. Make a new one in the browser and scan it."
            "from the future" -> "That QR's time is ahead of this phone's clock. Check the date and time on the computer and on this phone, then make a new QR."
            "bad signature" -> "That QR is not signed by the browser key it names, so it was not taken. Nothing was sent. Only scan a QR from the Favilla button in your browser's toolbar."
            "unknown version" -> "That QR is from a newer Favilla extension than this app understands. Update the Favilla app."
            else -> "That QR is not in the form Favilla's extension makes, so it was not taken. Nothing was sent. Make a new one from the Favilla button in the browser's toolbar."
        }
    }
}
