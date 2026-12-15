// BitcoinLive.kt - while BITCOIN is on the screen, keep one line open to the
// server: read every wallet once, subscribe to each watched address and to new
// blocks, and bring a changed wallet in line the moment the server says so, as
// Sparrow does (firmware issue #118). A dropped line is dialled again with a
// backoff. Twin of BitcoinLive in favilla-ios App/Bitcoin/BitcoinLive.swift.
//
// There is no background line here: that is a separate WorkManager job, off
// until the owner turns it on, and not built yet (see PARITY).
package io.favillakey.app

import android.content.Context
import io.favillakey.protocol.WalletSync
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.min

object BitcoinLive {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var job: Job? = null
    @Volatile private var running = false

    fun start(ctx: Context) {
        if (running) return
        running = true
        val app = ctx.applicationContext
        job = scope.launch { loop(app) }
    }

    fun stop() {
        running = false
        job?.cancel(); job = null
        BitcoinStore.live = false
    }

    /** The wallet set changed (added, removed, re-imported): drop the line and open a fresh one. */
    fun restart(ctx: Context) { if (running) { stop(); start(ctx) } }

    private suspend fun loop(ctx: Context) {
        var backoff = 2_000L
        while (running) {
            if (BitcoinStore.wallets.isEmpty()) { delay(1_500); continue }
            var conn: ElectrumConnection? = null
            try {
                conn = connectFirst(ctx) ?: run { delay(backoff); backoff = min(backoff * 2, 60_000L); null }
                if (conn == null) continue
                backoff = 2_000L
                session(conn)
            } catch (_: Exception) {
            } finally {
                conn?.onNotification = null
                runCatching { conn?.close() }
                BitcoinStore.live = false
            }
            if (running) delay(backoff).also { backoff = min(backoff * 2, 60_000L) }
        }
    }

    private suspend fun connectFirst(ctx: Context): ElectrumConnection? {
        for (s in BitcoinStore.liveServers()) {
            val c = ElectrumConnection(s, ctx)
            try { c.open(); return c } catch (_: Exception) { runCatching { c.close() } }
        }
        return null
    }

    private suspend fun session(conn: ElectrumConnection) {
        val now = (System.currentTimeMillis() / 1000).toInt()
        val scriptWallet = HashMap<String, BitcoinWallet>()
        val status = HashMap<String, String>()
        // Read each wallet once (a wallet never read gets a full read), then subscribe to its addresses.
        for (w in BitcoinStore.wallets.toList()) {
            if (!running || conn.closed) return
            val d = w.parsed ?: continue
            if (w.data.histories == null) runCatching { WalletSync.sync(d, w.data, conn, now) {} }
            val st = runCatching { WalletSync.subscribe(d, w.data, conn) }.getOrNull() ?: continue
            for ((h, s) in st) { scriptWallet[h] = w; status[h] = s }
            BitcoinStore.invalidateView(w.id)
        }
        runCatching { conn.call("blockchain.headers.subscribe", emptyList()) }
        BitcoinStore.persistNow()
        BitcoinStore.live = true

        val changed = Channel<Pair<String, String>>(Channel.CONFLATED)
        val headers = Channel<Int>(Channel.CONFLATED)
        conn.onNotification = { method, params ->
            when (method) {
                "blockchain.scripthash.subscribe" -> {
                    val h = params.getOrNull(0) as? String
                    val s = params.getOrNull(1) as? String ?: ""
                    if (h != null) changed.trySend(h to s)
                }
                "blockchain.headers.subscribe" -> {
                    val height = ((params.getOrNull(0) as? Map<*, *>)?.get("height")) as? Int
                    if (height != null) headers.trySend(height)
                }
            }
        }

        val workers = listOf(
            scope.launch {
                for ((h, s) in changed) {
                    if (!running || conn.closed) break
                    if (status[h] == s) continue                 // the first push often echoes the status we have
                    status[h] = s
                    val w = scriptWallet[h] ?: continue
                    val d = w.parsed ?: continue
                    val before = BitcoinStore.view(w)?.balance ?: 0L
                    val grew = runCatching { WalletSync.refresh(d, w.data, h, conn) }.getOrDefault(false)
                    if (grew) runCatching { WalletSync.subscribe(d, w.data, conn) }.getOrNull()?.forEach { (hh, ss) -> scriptWallet[hh] = w; status[hh] = ss }
                    BitcoinStore.invalidateView(w.id)
                    BitcoinStore.persistNow()
                    val after = BitcoinStore.view(w)?.balance ?: 0L
                    BitcoinStore.liveNote = when {
                        after > before -> "Payment arriving in ${w.name}"
                        else -> "${w.name} updated"
                    }
                }
            },
            scope.launch {
                for (height in headers) {
                    if (!running || conn.closed) break
                    var moved = false
                    for (w in BitcoinStore.wallets.toList()) if (height > w.data.tip) { WalletSync.newTip(w.data, height); BitcoinStore.invalidateView(w.id); moved = true }
                    if (moved) { BitcoinStore.persistNow(); BitcoinStore.liveNote = "New block $height" }
                }
            },
            scope.launch { while (isActive && running && !conn.closed) { delay(50_000); runCatching { conn.call("server.ping", emptyList()) } } },
        )

        while (running && !conn.closed) delay(1_000)
        workers.forEach { it.cancel() }
        changed.close(); headers.close()
    }
}
