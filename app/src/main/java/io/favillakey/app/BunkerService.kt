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
    private val http = OkHttpClient.Builder().pingInterval(30, TimeUnit.SECONDS).build()
    private val seen = HashMap<String, Long>()
    private val queue = Channel<Pair<String, ByteArray>>(Channel.UNLIMITED)
    private var sockets = mutableListOf<WebSocket>()
    private var info: Bunker.Info? = null
    private var running = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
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
        val i = info ?: return
        connect(i)
        post("Listening for sign-in requests")
        // 2. serve requests as they arrive, in bursts.
        while (scope.isActive) {
            val first = queue.receive()
            val batch = ArrayList<Pair<String, ByteArray>>()
            batch.add(first)
            while (true) { val more = queue.tryReceive().getOrNull() ?: break; batch.add(more) }
            val fresh = batch.filter { (id, _) -> seen[id]?.let { System.currentTimeMillis() - it < 600_000 } != true }
            if (fresh.isEmpty()) continue
            serve(fresh, i)
        }
    }

    private suspend fun serve(reqs: List<Pair<String, ByteArray>>, i: Bunker.Info) {
        try {
            val outcome = KeyClient.session(this) { ch, _ ->
                Bunker.serve(
                    reqs,
                    caller = { cmd, body -> ch.request(cmd, body, timeoutMs = 12_000) },
                    publish = { msgs -> publishAll(msgs, i.relays) },
                    deadlineMs = System.currentTimeMillis() + 30_000,
                    seen = { ids -> val now = System.currentTimeMillis(); ids.forEach { seen[it] = now } },
                    log = { KeyClient.log("bunker: $it") },
                )
            }
            outcome.error?.let { post("A request couldn't be served: $it") }
            if (outcome.taken > 0) post("Signed ${outcome.taken} request${if (outcome.taken == 1) "" else "s"}; listening")
        } catch (e: Exception) {
            KeyClient.log("bunker: serve failed: ${e.message}")
            post("The KEY couldn't be reached; listening")
        }
    }

    // ---- relays

    private fun connect(i: Bunker.Info) {
        val since = System.currentTimeMillis() / 1000 - 10
        val authors = JSONArray(i.all)
        val filter = """{"kinds":[24133],"#p":${authors},"since":$since}"""
        val req = """["REQ","b",$filter]"""
        for (url in i.relays) {
            val ws = http.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) { webSocket.send(req) }
                override fun onMessage(webSocket: WebSocket, text: String) { onRelay(text) }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { KeyClient.log("bunker: relay $url dropped (${t.message}); will reconnect") ; reconnect(url, req) }
            })
            sockets.add(ws)
        }
    }

    private fun reconnect(url: String, req: String) {
        if (!scope.isActive) return
        scope.launch {
            delay(5000)
            if (!scope.isActive) return@launch
            val ws = http.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) { webSocket.send(req) }
                override fun onMessage(webSocket: WebSocket, text: String) { onRelay(text) }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { reconnect(url, req) }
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
        if (id.isEmpty() || seen[id] != null) return
        queue.trySend(id to ev.toString().toByteArray(Charsets.UTF_8))
    }

    /** Send each reply frame to every relay; count a frame as sent on its first OK. */
    private suspend fun publishAll(frames: List<String>, relays: List<String>): Int {
        var sent = 0
        for (frame in frames) if (publishOne(frame, relays)) sent++
        return sent
    }

    private suspend fun publishOne(frame: String, relays: List<String>): Boolean {
        val id = try { JSONArray(frame).optJSONObject(1)?.optString("id") } catch (e: Exception) { null } ?: return false
        val ok = Channel<Boolean>(relays.size)
        val wss = relays.map { url ->
            http.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) { webSocket.send(frame) }
                override fun onMessage(webSocket: WebSocket, text: String) {
                    val a = try { JSONArray(text) } catch (e: Exception) { return }
                    if (a.optString(0) == "OK" && a.optString(1) == id) ok.trySend(a.optBoolean(2))
                }
            })
        }
        return try {
            withTimeoutOrNull(6000) {
                repeat(relays.size) { if (ok.receive()) return@withTimeoutOrNull true }
                false
            } ?: false
        } finally { wss.forEach { it.cancel() } }
    }

    override fun onDestroy() {
        running = false
        sockets.forEach { it.cancel() }
        sockets.clear()
        scope.cancel()
        super.onDestroy()
    }
}
