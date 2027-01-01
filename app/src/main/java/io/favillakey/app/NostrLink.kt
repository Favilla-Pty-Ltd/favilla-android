// NostrLink.kt - how the Nostr client's calls reach the KEY.
//
// The client is the KEY's own PWA in a web view (NostrClient.kt). Every call
// it makes to the KEY, fetch("http://<key>/api/..."), is handed here and sent
// one of two ways:
//  - Bluetooth: the KEY in its NOSTR Bluetooth mode. Each call is one API
//    request (0x3A) on the paired app channel; the answer comes back encrypted
//    (0xB8). The link stays up while the client runs and steps aside when
//    another part of the app needs the KEY.
//  - Wi-Fi: the KEY in its normal NOSTR mode on the same network, as the PWA
//    in a browser reaches it. Local addresses only.
// The twin of App/KeyApi.swift and App/NostrLink.swift in the iPhone app.
//
// NOT RUN ON A PHONE YET (written 2 Dec 2026 before the test phone arrived).
package io.favillakey.app

import android.content.Context
import io.favillakey.protocol.ApiRequest
import io.favillakey.protocol.ApiResponse
import io.favillakey.protocol.ApiWire
import io.favillakey.protocol.AppChannel
import io.favillakey.protocol.KeyChannel
import io.favillakey.protocol.KeyFailure
import io.favillakey.protocol.KeyRefused
import io.favillakey.protocol.u8
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL

object NostrLink {
    const val NOT_PAIRED = "Pair the app with the KEY first: Favilla > Settings > PAIR THE APP."
    const val NOT_NOSTR_BT = "Your KEY isn't in Bluetooth mode. On the KEY: Settings > Network > Change mode > Bluetooth."
    const val VAULT_MODE = "The KEY is in VAULT mode. The Nostr client starts when the KEY is in NOSTR Bluetooth mode."
    const val LOCKED = "Your KEY is locked. Enter the NOSTR PIN on the KEY."

    private var link: BleLink? = null
    private var ch: KeyChannel? = null
    /** After a failed connect: the reason, given to the calls that follow until this time, so a page that asks every second does not redial every second. */
    private var holdUntil = 0L
    private var holdWhy = ""
    /** What the link is doing, for the Settings page. */
    @Volatile var state: String = "Not connected"
        private set

    suspend fun send(ctx: Context, r: ApiRequest): ApiResponse = if (Store.nostrRoute == "bluetooth") bluetooth(ctx, r) else wifi(r)

    // ---- Bluetooth

    /** Close the client's link. Call with KeyClient.one held. */
    fun dropLocked() {
        link?.close()
        link = null; ch = null; clientUses = false
        if (state == "Connected") state = "Not connected"
    }

    /** The client went out of sight for good, or the route changed. */
    suspend fun close() { KeyClient.one.withLock { dropLocked(); holdUntil = 0 } }

    private suspend fun open(ctx: Context): KeyChannel {
        ch?.let { return it }
        val now = System.currentTimeMillis()
        if (now < holdUntil) throw KeyFailure(holdWhy)
        if (Store.pairingActive) throw KeyFailure("The app is pairing with your KEY.")
        val creds = Store.credentials() ?: throw KeyFailure(NOT_PAIRED)
        val address = Store.trustedAddress ?: throw KeyFailure(NOT_PAIRED)
        val l = BleLink(ctx.applicationContext, KeyClient::log)
        try {
            state = "Connecting"
            l.open(BleLink.trustedDevice(ctx, address), bond = false)
            val c = KeyChannel(l, creds, Store)
            c.log = KeyClient::log
            l.onNotify = c::onNotify
            l.onClosed = {
                c.linkClosed("The KEY dropped the link.")
                if (link === l) { link = null; ch = null; state = "Not connected"; droppedAt = System.currentTimeMillis() }
            }
            // A code the KEY scanned itself (11js): the nudge says when to ask, and so does every connect.
            val appCtx = ctx.applicationContext
            c.onScanned = { ScannedByKey.ask(appCtx, "nudge") }
            val hello = try { c.start(); c.hello() } catch (e: KeyRefused) { throw KeyFailure(AppChannel.statusText(e.status)) }
            Store.lastLife = hello.life
            if (hello.life != 3) throw KeyFailure(if (hello.isVault) VAULT_MODE else NOT_NOSTR_BT)
            link = l; ch = c; state = "Connected"
            KeyClient.log("nostr link: up")
            ScannedByKey.ask(appCtx, "connected")
            return c
        } catch (e: KeyFailure) {
            l.close()
            state = e.text
            holdWhy = e.text; holdUntil = System.currentTimeMillis() + 5000
            KeyClient.log("nostr link: ${e.text}")
            throw e
        }
    }

    /** When the link last dropped by itself (the KEY's camera stops Bluetooth while it scans). */
    @Volatile private var droppedAt = 0L
    fun droppedAgo(): Long = if (droppedAt == 0L) Long.MAX_VALUE else System.currentTimeMillis() - droppedAt
    val isUp: Boolean get() = ch != null

    // ---- the same kept link, for signing for other apps (NIP-55, firmware issue #181)

    /** The Nostr client used the link last: it is the client's to keep or close. False: only the signer
     *  has, and the link is closed again a while after its last request. */
    @Volatile private var clientUses = false
    @Volatile private var signerAt = 0L
    private const val SIGNER_IDLE_MS = 45_000L

    /** One app-channel request on the kept link: connects if it has to, stays connected afterwards, so a
     *  run of signatures pays for one connection. The lock is held for this one request only, so the
     *  client's own calls go on between them. Throws KeyFailure when the KEY is not there, is locked or
     *  is in another mode (the reason is then kept for 5 s, so the next asks fail at once). */
    suspend fun request(ctx: Context, cmd: Int, body: ByteArray, timeoutMs: Long = 8000): AppChannel.Answer = withContext(Dispatchers.IO) {
        KeyClient.one.withLock {
            val c = open(ctx)
            signerAt = System.currentTimeMillis()
            try { c.request(cmd, body, timeoutMs) } catch (e: KeyFailure) { dropLocked(); throw e }
        }
    }

    /** Called a while after a signer request: closes a link only the signer was using and has stopped using. */
    suspend fun closeIfSignerIdle() {
        KeyClient.one.withLock {
            if (!clientUses && link != null && System.currentTimeMillis() - signerAt >= SIGNER_IDLE_MS) { dropLocked(); KeyClient.log("nostr link: closed, no app has asked for 45 s") }
        }
    }
    const val signerIdleMs = SIGNER_IDLE_MS

    private suspend fun bluetooth(ctx: Context, r: ApiRequest): ApiResponse = withContext(Dispatchers.IO) {
        val body = ApiWire.encode(r) ?: throw KeyFailure("request too large or not an /api/ call")
        KeyClient.one.withLock {
            val c = open(ctx)
            clientUses = true
            val a = try { c.request(AppChannel.C_API, body, r.timeoutMs) } catch (e: KeyFailure) {
                dropLocked()                 // the next call dials again
                throw e
            }
            when (a.rsp) {
                AppChannel.R_API -> ApiWire.decodeAnswer(a.body) ?: throw KeyFailure("The KEY's answer couldn't be read.")
                AppChannel.R_ERR -> {
                    val st = if (a.body.isEmpty()) 0xFF else a.body.u8(0)
                    when (st) {
                        0x04 -> { dropLocked(); holdWhy = VAULT_MODE; holdUntil = System.currentTimeMillis() + 5000; state = VAULT_MODE; throw KeyFailure(VAULT_MODE) }
                        0x05 -> throw KeyFailure(LOCKED)
                        // Busy: the page tries again, as it does over Wi-Fi.
                        0x06 -> ApiResponse(503, "application/json", "{\"error\":\"busy\",\"retry_in\":2}".toByteArray())
                        else -> throw KeyFailure(AppChannel.statusText(st))
                    }
                }
                else -> throw KeyFailure("The KEY answered with something this app doesn't know.")
            }
        }
    }

    // ---- Wi-Fi

    /** Is the KEY answering on Wi-Fi at the address the client last used? Asked only on the hand-over
     *  page, over Bluetooth, while the KEY is not found; only a local address, and only the KEY's own
     *  heartbeat counts (firmware issue #180). */
    suspend fun keyOnWifi(): Boolean = withContext(Dispatchers.IO) {
        val host = ApiWire.wifiTarget("localhost", Store.wifiHost) ?: return@withContext false
        if (!ApiWire.isLocal(host)) return@withContext false
        try {
            val c = URL("http://$host/api/link").openConnection() as HttpURLConnection
            try {
                c.requestMethod = "GET"; c.connectTimeout = 2500; c.readTimeout = 2500; c.useCaches = false; c.instanceFollowRedirects = false
                val status = c.responseCode
                val body = (if (status >= 400) c.errorStream else c.inputStream)?.use { s -> val b = ByteArray(400); val n = s.read(b); if (n <= 0) "" else if (s.read() >= 0) " ".repeat(400) else String(b, 0, n) } ?: ""
                io.favillakey.protocol.KeyMenu.Connection.isKey(status, body)
            } finally { c.disconnect() }
        } catch (e: Exception) { false }
    }

    private suspend fun wifi(r: ApiRequest): ApiResponse = withContext(Dispatchers.IO) {
        val host = ApiWire.wifiTarget(r.host, Store.wifiHost) ?: throw KeyFailure("No KEY address yet: connect to the KEY in the client, or enter its address in Favilla > Settings.")
        if (r.method != "GET" && r.method != "POST") throw KeyFailure("not a GET or POST")
        val c = URL("http://$host${r.path}").openConnection() as HttpURLConnection
        try {
            c.requestMethod = r.method
            c.connectTimeout = minOf(r.timeoutMs, 8000).toInt()
            c.readTimeout = r.timeoutMs.toInt()
            c.useCaches = false
            c.instanceFollowRedirects = false
            for ((k, v) in r.headers) if (!k.equals("host", true) && !k.equals("content-length", true)) c.setRequestProperty(k, v)
            if (r.method == "POST") { c.doOutput = true; c.outputStream.use { it.write(r.body) } }
            val status = c.responseCode
            val stream = if (status >= 400) c.errorStream else c.inputStream
            val data = stream?.use { it.readBytes() } ?: ByteArray(0)
            // Remember the KEY the page paired with.
            if (!r.host.lowercase().startsWith("localhost") && ApiWire.isLocal(r.host)) Store.wifiHost = r.host
            ApiResponse(status, c.contentType ?: "", data)
        } catch (e: SocketTimeoutException) {
            throw KeyFailure("The KEY didn't answer in time.")
        } catch (e: java.io.IOException) {
            throw KeyFailure("The KEY isn't reachable on this network (${e.javaClass.simpleName}).")
        } finally {
            c.disconnect()
        }
    }
}
