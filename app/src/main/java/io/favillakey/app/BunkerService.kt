// BunkerService.kt - "Sign for other apps" (the bunker, NIP-46), the Android
// twin of the iPhone app's BunkerService. A foreground service: it reads the
// KEY's bunker identity (BUNKER_INFO), listens on the relays for NIP-46
// requests addressed to the bunker keys, hands each to the KEY (which signs the
// reply in its NOSTR door), and publishes the reply. The phone never holds the
// Nostr key; the serve loop and byte decoders are in the protocol module and
// tested on Linux (Bunker). Off by default; it holds the KEY's Bluetooth link
// in bursts while it serves.
//
// Not yet: the KEY's Bluetooth wake nudge (R_NUDGE) and background push through
// relay.favillakey.io, so this serves requests that arrive while the service is
// running. Compile-verified; not run against a KEY.
//
// Read through on 30 Dec 2026 (firmware issue #181, before NIP-55 is built on the
// same KEY commands). Put right then: the seen list and the sockets are touched
// from the relays' threads and the serve loop, so both are now safe for that;
// BUNKER_INFO is asked again at every serve (the protocol asks for it "at each
// connect", and a link made since the service started has a new bunker key that
// was never listened for); a request the KEY could not be reached for is kept
// and tried again for a minute, where it used to be dropped; a relay that fails
// while a reply is published no longer holds the others up for six seconds; the
// seen list is trimmed. Known limit, not changed: the service's type is
// dataSync, which Android 15 and later stop after six hours in a day (onTimeout
// below stops it cleanly and says so). The type that has no limit,
// connectedDevice, needs another manifest permission: the owner's decision.
package io.favillakey.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import io.favillakey.protocol.AppChannel
import io.favillakey.protocol.Bunker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import java.util.concurrent.TimeUnit

class BunkerService : Service() {
    companion object {
        const val CHANNEL = "bunker"
        private val http by lazy { OkHttpClient.Builder().pingInterval(30, TimeUnit.SECONDS).build() }
        /** The relays to listen and publish on: the KEY's own, and those named by apps that signed in with
         *  "Sign in with Favilla" (firmware issue #183), for as long as they are paired. */
        fun relaysOf(i: Bunker.Info): List<String> = i.relays + io.favillakey.protocol.SignIn.extraRelays(Store.signInRelays, i.relays)
        /** An app was just let in: ask the KEY for its keys again (the new app has its own) and listen again. */
        fun refresh() { val s = live ?: return; s.scope.launch { s.reread() } }
        /** Send each reply frame to every relay; count a frame as sent on its first OK. `all`: wait for
         *  every relay's answer (a sign-in's answer: the first OK must not cancel the others). A reply to an
         *  app that signed in with relays of its own gets a second and a half more after the first OK, so
         *  it reaches that app's relays and a dead relay does not hold every reply (firmware issue #183). */
        suspend fun publishTo(frames: List<String>, relays: List<String>, all: Boolean = false): Int {
            var sent = 0
            val lines = Store.signInRelays
            for (frame in frames) {
                val linger = if (all) 2000L else if (io.favillakey.protocol.SignIn.forSignedInApp(frame, lines)) 1500L else 0L
                if (publishOne(frame, relays, linger)) sent++
            }
            return sent
        }

        // ---- an app just let in: listen for it before its answer goes out (firmware issue #183, 1 Jan 2027)
        //
        // The other app sends its first request (switch_relays) the moment it has the KEY's answer, to the
        // relays its code named, and kind 24133 is not kept by relays. So the phone is subscribed there,
        // for the app's new bunker key, before the answer is published. These sockets belong to the
        // process, not to the service: they are up before the service is (it may have been off), and what
        // they hear waits for it. The service is a foreground service, so it carries on behind other apps.

        private val holdScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        private val held = java.util.concurrent.CopyOnWriteArrayList<WebSocket>()
        private val heldUp = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        private val heldSeen = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        private val heldFaults = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        private val backlog = java.util.concurrent.ConcurrentLinkedQueue<String>()
        private val heldAsks = java.util.concurrent.atomic.AtomicInteger(0)
        @Volatile private var holdGen = 0
        @Volatile private var holdUntil = 0L
        @Volatile private var holdCap = 0L
        @Volatile private var heldClient = ""
        val holding: Boolean get() = System.currentTimeMillis() < holdUntil
        /** Requests heard from the app being waited for. */
        val asks: Int get() = heldAsks.get()

        /** Subscribe for the new app on the relays its code named, and on the KEY's own when they are
         *  known. Returns at once; `heldReady` waits for the subscriptions. */
        fun hold(client: String, bunkerKey: String, relays: List<String>) {
            endHold()
            val g = ++holdGen
            heldClient = client.lowercase(); heldAsks.set(0); heldSeen.clear(); heldUp.clear(); heldFaults.clear()
            val now = System.currentTimeMillis()
            holdUntil = now + 60_000; holdCap = now + 180_000
            val req = "[\"REQ\",\"app\",{\"kinds\":[24133],\"#p\":[\"${bunkerKey.lowercase()}\"],\"since\":${now / 1000 - 10}}]"
            val own = live?.info?.relays ?: emptyList()
            for (url in (relays + own).distinct()) listenHeld(url, req, g)
            holdScope.launch {
                while (holdGen == g && holding) delay(1000)
                if (holdGen == g) endHold()
            }
        }

        /** How many of these relays have their subscription up; waits `ms` at most for all of them. */
        suspend fun heldReady(relays: List<String>, ms: Long = 3000): Int {
            val end = System.currentTimeMillis() + ms
            while (System.currentTimeMillis() < end && !relays.all { it in heldUp }) delay(100)
            return relays.count { it in heldUp }
        }

        /** True once the app being waited for has asked something, false if `ms` pass first. */
        suspend fun firstAsk(ms: Long): Boolean {
            val end = System.currentTimeMillis() + ms
            while (heldAsks.get() == 0 && System.currentTimeMillis() < end && holding) delay(200)
            return heldAsks.get() > 0
        }

        /** The hold is over: the service listens on, with the new key and relays. */
        fun endHold() {
            if (held.isEmpty() && holdUntil == 0L) return
            holdGen++
            holdUntil = 0L
            val old = held.toList(); held.clear(); old.forEach { it.cancel() }
            heldUp.clear()
            KeyClient.log("sign-in: the new app sent ${heldAsks.get()} request(s) while Favilla listened for it")
            refresh()
        }

        private fun listenHeld(url: String, req: String, g: Int) {
            val ws = try {
                http.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) { webSocket.send(req) }
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        if (holdGen != g) return
                        val j = try { JSONArray(text) } catch (e: Exception) { return }
                        when (j.optString(0)) {
                            "EOSE" -> heldUp.add(url)                       // the subscription is up
                            "EVENT" -> {
                                val ev = j.optJSONObject(2) ?: return
                                if (ev.optInt("kind") == 24133 && ev.optString("pubkey").lowercase() == heldClient && heldSeen.add(ev.optString("id"))) {
                                    heldAsks.incrementAndGet()
                                    // Its first requests follow each other: stay for the next, three minutes at most.
                                    holdUntil = minOf(holdCap, maxOf(holdUntil, System.currentTimeMillis() + 30_000))
                                }
                                val s = live
                                if (s != null) s.onRelay(text) else backlog.add(text)
                            }
                        }
                    }
                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        if (!held.remove(webSocket)) return                 // cancelled by us
                        // Once a relay a hold: which relay would not listen, and the system's own error.
                        if (url !in heldUp && heldFaults.add(url)) KeyClient.log("sign-in: could not listen on ${io.favillakey.protocol.SignIn.Words.host(url)}: ${reason(t)}")
                        heldUp.remove(url)
                        holdScope.launch { delay(2000); if (holdGen == g && holding) listenHeld(url, req, g) }
                    }
                })
            } catch (e: Exception) { return }                               // not an address OkHttp takes
            held.add(ws)
        }

        private suspend fun publishOne(frame: String, relays: List<String>, lingerMs: Long = 0): Boolean {
            val id = try { JSONArray(frame).optJSONObject(1)?.optString("id") } catch (e: Exception) { null } ?: return false
            val ok = Channel<Boolean>(relays.size)
            val wss = relays.map { url ->
                http.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) { webSocket.send(frame) }
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        val a = try { JSONArray(text) } catch (e: Exception) { return }
                        if (a.optString(0) == "OK" && a.optString(1) == id) ok.trySend(a.optBoolean(2))
                    }
                    // A relay that cannot be reached answers "no" at once, so it does not hold the others up.
                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { ok.trySend(false) }
                })
            }
            return try {
                var left = relays.size
                val took = withTimeoutOrNull(6000) {
                    while (left > 0) { left--; if (ok.receive()) return@withTimeoutOrNull true }
                    false
                } ?: false
                // The other relays get a little longer: the first OK may be from a relay the app is not on.
                if (took && lingerMs > 0 && left > 0) withTimeoutOrNull(lingerMs) { while (left > 0) { left--; ok.receive() } }
                took
            } finally { wss.forEach { it.cancel() } }
        }
        /** The system's error as one line for the log: what kind, and its own words. Never anything of an event. */
        fun reason(t: Throwable): String = t.javaClass.simpleName + (t.message?.let { ": " + it.take(80) } ?: "")

        /** The sign-in answer to every relay the app named, each answering for itself (firmware issue #183,
         *  the iPhone bench of 2 Jan 2027: an app's only relay did not answer and the log could not say
         *  which or why). 6 s at most; once one has taken it the rest get 2 s more. Empty when a relay took
         *  it, or the app is already asking; else each relay that failed and why. The hold is ended when
         *  none took it. */
        suspend fun deliver(frame: String, relays: List<String>, what: String): List<Pair<String, String>> {
            val id = try { JSONArray(frame).optJSONObject(1)?.optString("id") } catch (e: Exception) { null } ?: ""
            val said = Channel<Triple<String, Boolean, String>>(relays.size + 1)
            val wss = relays.mapNotNull { url ->
                try {
                    http.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
                        override fun onOpen(webSocket: WebSocket, response: Response) { webSocket.send(frame) }
                        override fun onMessage(webSocket: WebSocket, text: String) {
                            val a = try { JSONArray(text) } catch (e: Exception) { return }
                            if (a.optString(0) == "OK" && a.optString(1) == id)
                                said.trySend(Triple(url, a.optBoolean(2), "the relay refused it: " + a.optString(3).ifEmpty { "no reason given" }.take(80)))
                        }
                        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { said.trySend(Triple(url, false, reason(t))) }
                    })
                } catch (e: Exception) { said.trySend(Triple(url, false, "not an address")); null }
            }
            val failed = LinkedHashMap<String, String>()
            var taken = false
            try {
                var left = relays.size
                withTimeoutOrNull(6000) {
                    while (left > 0 && !taken) { val r = said.receive(); left--; if (r.second) taken = true else failed[r.first] = r.third }
                }
                if (taken && left > 0) withTimeoutOrNull(2000) { while (left > 0) { val r = said.receive(); left--; if (!r.second) failed[r.first] = r.third } }
                // Nothing heard from a relay in the 6 s, and no relay took it: that is its fault too.
                if (!taken) for (u in relays) if (u !in failed) failed[u] = "no answer in 6 s"
            } finally { wss.forEach { it.cancel() } }
            if (failed.isNotEmpty()) KeyClient.log("$what: did not take the answer: " + io.favillakey.protocol.SignIn.Words.faultLine(failed.toList()))
            KeyClient.log("$what: " + if (taken) "the answer is with the app's relays" else "no relay took the answer")
            if (taken || asks > 0) return emptyList()
            endHold()
            return failed.toList()
        }

        @Volatile private var live: BunkerService? = null
        /** A reply the NIP-55 sheet collected from the KEY that was not its own: a relay client's, when this
         *  service is on. It is published as it would have been. */
        fun stray(message: String) {
            if (io.favillakey.protocol.SignIn.Answers.sift(listOf(message)).isEmpty()) return   // kept for its run, or a later copy
            val s = live ?: return
            val relays = s.info?.let { relaysOf(it) } ?: return
            s.scope.launch { publishTo(listOf(message), relays) }
        }
        /** A link just made has a new bunker key (firmware issue #189): listen for it now, on the KEY's
         *  relays, and say whether a relay's subscription came up inside `ms`. The other app can send its
         *  `connect` a second after the link is filled in, so this comes before the link goes into the box.
         *  False when the service is not running. */
        suspend fun listenFor(info: Bunker.Info, ms: Long = 4000): Boolean {
            val s = live ?: return false
            s.info = info
            s.up.set(0)
            s.connect(info)
            val end = System.currentTimeMillis() + ms
            while (System.currentTimeMillis() < end && s.up.get() == 0) delay(100)
            return s.up.get() > 0
        }
        val running: Boolean get() = live != null
        /** The KEY's relays as the service last heard them; empty when it is not running. */
        val relays: List<String> get() = live?.info?.relays ?: emptyList()
        fun start(ctx: Context) {
            Store.bunkerOn = true
            androidx.core.content.ContextCompat.startForegroundService(ctx, Intent(ctx, BunkerService::class.java))
        }
        fun stop(ctx: Context) {
            Store.bunkerOn = false
            ctx.stopService(Intent(ctx, BunkerService::class.java))
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    /** Request ids already handed to the KEY, with when. Touched by the relays' threads and the serve loop. */
    private val seen = java.util.concurrent.ConcurrentHashMap<String, Long>()
    /** When each waiting request arrived, so one the KEY could not be reached for is not tried for ever. */
    private val arrived = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val queue = Channel<Pair<String, ByteArray>>(Channel.UNLIMITED)
    private val sockets = java.util.concurrent.CopyOnWriteArrayList<WebSocket>()
    @Volatile private var info: Bunker.Info? = null
    @Volatile private var running = false
    @Volatile private var listening: List<String> = emptyList()
    /** Relays whose subscription has come up (EOSE) since the listener was last started. */
    private val up = java.util.concurrent.atomic.AtomicInteger(0)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        live = this
        val mgr = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26 && mgr.getNotificationChannel(CHANNEL) == null) {
            mgr.createNotificationChannel(NotificationChannel(CHANNEL, "Sign for other apps", NotificationManager.IMPORTANCE_LOW))
        }
    }

    private fun note(text: String): Notification = NotificationCompat.Builder(this, CHANNEL)
        .setContentTitle("Favilla can sign for your apps")
        .setContentText(text)
        .setSmallIcon(R.drawable.mode_nostr)
        .setOngoing(true)
        .build()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (Build.VERSION.SDK_INT >= 34)
            startForeground(1, note("Starting…"), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(1, note("Starting…"))
        if (!running) { running = true; scope.launch { run() } }
        return START_STICKY
    }

    private fun post(text: String) {
        try { getSystemService(NotificationManager::class.java).notify(1, note(text)) } catch (e: Exception) {}
    }

    private suspend fun run() {
        // 1. the KEY's bunker identity. Retry until it answers or the service stops.
        while (scope.isActive && info == null) {
            try {
                val i = KeyClient.session(this) { ch, _ ->
                    val a = ch.request(AppChannel.C_BUNKER_INFO, Bunker.infoWithKeys, timeoutMs = 6000)
                    if (a.rsp == AppChannel.R_BUNKER_INFO) Bunker.decodeInfo(a.body) else null
                }
                if (i != null) { info = i; KeyClient.log("bunker: identity read, ${i.all.size} key(s), ${i.relays.size} relay(s)") }
                else { post("Waiting for the KEY in NOSTR Bluetooth mode"); delay(5000) }
            } catch (e: Exception) { post("Waiting for the KEY in NOSTR Bluetooth mode"); delay(5000) }
        }
        connect(info ?: return)
        post("Listening for sign-in requests")
        // What was heard for a new app before this service was up.
        while (true) { onRelay(backlog.poll() ?: break) }
        // 2. serve requests as they arrive, in bursts.
        while (scope.isActive) {
            val first = queue.receive()
            val batch = ArrayList<Pair<String, ByteArray>>()
            batch.add(first)
            while (true) { val more = queue.tryReceive().getOrNull() ?: break; batch.add(more) }
            val now = System.currentTimeMillis()
            for (k in seen.keys) if (now - (seen[k] ?: now) > 600_000) seen.remove(k)
            val fresh = batch.distinctBy { it.first }.filter { (id, _) -> seen[id] == null }
            if (fresh.isEmpty()) continue
            serve(fresh)
        }
    }

    /** Android 15 and later stop a dataSync service after six hours in a day: stop cleanly and say so. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        KeyClient.log("bunker: Android stopped the service (its six hours for today are used)")
        post("Stopped by Android after six hours. Open Favilla to turn it on again.")
        Store.bunkerOn = false
        stopSelf()
    }

    private suspend fun serve(reqs: List<Pair<String, ByteArray>>) {
        try {
            val outcome = KeyClient.session(this) { ch, _ ->
                // BUNKER_INFO at each connect: the KEY then makes links with their own bunker keys, and a
                // link made since the last look has a key the relays were never asked about.
                val a = ch.request(AppChannel.C_BUNKER_INFO, Bunker.infoWithKeys, timeoutMs = 6000)
                val fresh = if (a.rsp == AppChannel.R_BUNKER_INFO) Bunker.decodeInfo(a.body) else null
                if (fresh != null && (fresh.all != info?.all || fresh.relays != info?.relays)) {
                    info = fresh
                    KeyClient.log("bunker: the KEY's keys or relays changed: ${fresh.all.size} key(s), ${fresh.relays.size} relay(s); listening again")
                    connect(fresh)
                }
                val i = info ?: fresh ?: throw io.favillakey.protocol.KeyFailure("the KEY gave no bunker identity")
                Bunker.serve(
                    reqs,
                    caller = { cmd, body -> ch.request(cmd, body, timeoutMs = 12_000) },
                    publish = { msgs -> io.favillakey.protocol.SignIn.Answers.sift(msgs).let { left -> if (left.isEmpty()) msgs.size else publishTo(left, relaysOf(i)) + (msgs.size - left.size) } },
                    deadlineMs = System.currentTimeMillis() + 30_000,
                    seen = { ids -> val now = System.currentTimeMillis(); ids.forEach { seen[it] = now } },
                    log = { KeyClient.log("bunker: $it") },
                )
            }
            outcome.error?.let { post("A request couldn't be served: $it") }
            if (outcome.taken > 0) post("Signed ${outcome.taken} request${if (outcome.taken == 1) "" else "s"}; listening")
            retryLater(reqs)
        } catch (e: Exception) {
            KeyClient.log("bunker: serve failed: ${e.message}")
            post("The KEY couldn't be reached; listening")
            retryLater(reqs)
        }
    }

    private suspend fun reread() {
        try {
            val fresh = KeyClient.session(this) { ch, _ ->
                val a = ch.request(AppChannel.C_BUNKER_INFO, Bunker.infoWithKeys, timeoutMs = 6000)
                if (a.rsp == AppChannel.R_BUNKER_INFO) Bunker.decodeInfo(a.body) else null
            } ?: return
            info = fresh
            KeyClient.log("bunker: keys read again: ${fresh.all.size} key(s), ${relaysOf(fresh).size} relay(s); listening again")
            connect(fresh)
        } catch (e: Exception) { KeyClient.log("bunker: could not read the keys again: ${(e as? io.favillakey.protocol.KeyFailure)?.text ?: e.javaClass.simpleName}") }
    }

    /** Requests the KEY did not take (busy, locked, out of reach): tried again in 5 s, for a minute from arrival. */
    private fun retryLater(reqs: List<Pair<String, ByteArray>>) {
        val now = System.currentTimeMillis()
        val keep = reqs.filter { (id, _) -> seen[id] == null && now - (arrived[id] ?: now) < 60_000 }
        for ((id, _) in reqs) if (keep.none { it.first == id }) arrived.remove(id)
        if (keep.isEmpty() || !scope.isActive) return
        KeyClient.log("bunker: ${keep.size} request(s) kept for another try")
        scope.launch { delay(5000); for (r in keep) queue.trySend(r) }
    }

    // ---- relays

    private fun connect(i: Bunker.Info) {
        // Listening again (the KEY's keys changed): the old sockets go first.
        val old = sockets.toList()
        sockets.clear()
        old.forEach { it.cancel() }
        val relays = relaysOf(i)
        listening = i.all + relays
        // During a hold the look back is longer: a request heard just before this listener came up is
        // asked for again here, and the seen list keeps it from going to the KEY twice.
        val since = System.currentTimeMillis() / 1000 - if (holding) 60 else 10
        val authors = JSONArray(i.all)
        val filter = """{"kinds":[24133],"#p":${authors},"since":$since}"""
        val req = """["REQ","b",$filter]"""
        for (url in relays) {
            val ws = http.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) { webSocket.send(req) }
                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (text.startsWith("[\"EOSE\"")) { if (sockets.contains(webSocket)) up.incrementAndGet(); return }
                    onRelay(text)
                }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (!sockets.remove(webSocket)) return        // cancelled by us: listening again, or stopping
                    KeyClient.log("bunker: a relay dropped (${t.javaClass.simpleName}); will reconnect"); reconnect(url, req, i.all + relays)
                }
            })
            sockets.add(ws)
        }
    }

    private fun reconnect(url: String, req: String, keys: List<String>) {
        if (!scope.isActive) return
        scope.launch {
            delay(5000)
            if (!scope.isActive || listening != keys) return@launch       // stopped, or listening for other keys now
            val ws = http.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) { webSocket.send(req) }
                override fun onMessage(webSocket: WebSocket, text: String) { onRelay(text) }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { if (sockets.remove(webSocket)) reconnect(url, req, keys) }
            })
            sockets.add(ws)
        }
    }

    private fun onRelay(text: String) {
        val j = try { JSONArray(text) } catch (e: Exception) { return }
        if (j.optString(0) != "EVENT") return
        val ev = j.optJSONObject(2) ?: return
        if (ev.optInt("kind") != 24133) return
        val id = ev.optString("id")
        if (id.isEmpty() || seen[id] != null || arrived.putIfAbsent(id, System.currentTimeMillis()) != null) return
        queue.trySend(id to ev.toString().toByteArray(Charsets.UTF_8))
    }

    override fun onDestroy() {
        running = false
        if (live === this) live = null
        val old = sockets.toList()
        sockets.clear()
        old.forEach { it.cancel() }
        scope.cancel()
        super.onDestroy()
    }
}
