// BitcoinStore.kt - the wallets BITCOIN mode holds and what it knows about them.
// A wallet here is watch-only: a descriptor (public keys, or numbered addresses,
// or a vault's public lock) and the transactions read from a server. No private
// key is ever on the phone; the KEY signs, by QR, in its BITCOIN door with its
// radios off. Twin of favilla-ios App/Bitcoin/BitcoinStore.swift.
//
// First slice (14 Dec 2026): the wallets, the demo data and the derived view.
// The Electrum client, live updates, sync, the vault spend pages and the QR
// flows are :app work still to come; the engine for all of it is in :protocol.
package io.favillakey.app

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.favillakey.protocol.AddressSet
import io.favillakey.protocol.ElectrumFailure
import io.favillakey.protocol.VaultLock
import io.favillakey.protocol.WalletSync
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import io.favillakey.protocol.BitcoinTx
import io.favillakey.protocol.Descriptor
import io.favillakey.protocol.hex
import io.favillakey.protocol.unhex
import io.favillakey.protocol.TxIn
import io.favillakey.protocol.TxOut
import io.favillakey.protocol.WalletData
import io.favillakey.protocol.WalletView

class BitcoinWallet(
    val id: String,
    var name: String,
    var descriptor: String,                // with its checksum
    var data: WalletData = WalletData(),
    var registered: Boolean = false,       // multisig: the owner said the KEY has registered it
    /** Multisig made by the guided setup (firmware issue #164): false until each KEY has said "It matches" for
     *  address 0 (step 4). Null for a wallet from before the setup, or one brought in from elsewhere. */
    var tested: Boolean? = null,
    var vaultRequest: ByteArray? = null,
    var vaultTx: ByteArray? = null,
) {
    val parsed: Descriptor? get() = Descriptor.parse(descriptor)
}

object BitcoinStore {
    val wallets = mutableStateListOf<BitcoinWallet>()
    /** The wallet the owner has opened, or null on the BITCOIN home page. */
    var open by mutableStateOf<BitcoinWallet?>(null)
    var infoFor by mutableStateOf<BitcoinWallet?>(null)       // the wallet whose details page is showing
    var adding by mutableStateOf(false)
    var finishing by mutableStateOf<BitcoinWallet?>(null)      // the multisig wallet whose guided setup is being carried on
    /** The owner's currency for showing amounts ("AUD", "USD"...), or "" for none (then no price is ever fetched). */
    var currency by mutableStateOf("")
    /** One bitcoin in that currency; set by the price fetch. */
    var price by mutableStateOf<Double?>(null)
    var priceProblem by mutableStateOf<String?>(null)
    /** The owner's own Electrum server, or null for the public ones Sparrow lists. */
    var server by mutableStateOf<ElectrumServer?>(null)
    val usingPublic: Boolean get() = server == null
    private fun serversToTry(): List<ElectrumServer> = server?.let { listOf(it) } ?: ElectrumServer.publicServers
    /** The servers BitcoinLive should try, in order (the owner's own, else the public ones). */
    fun liveServers(): List<ElectrumServer> = serversToTry()
    fun invalidateView(id: String) { viewCache.remove(id) }

    /** Bumped whenever a wallet's data changes. A page reads it once to subscribe to data changes, so it does NOT
     *  have to read the fast-changing status fields (live, liveNote, sync progress) and recompose on every tick. */
    var rev by mutableStateOf(0)

    /** A wallet's data changed: drop and rebuild its view off the caller's thread (so the next composition reads a
     *  ready view instead of rebuilding a 300-address view on the main thread), then signal the change. */
    fun walletChanged(w: BitcoinWallet) {
        viewCache.remove(w.id)
        runCatching { view(w) }          // pre-warm the cache on this (usually background) thread
        rev++
    }

    // ---- Live updates (BitcoinLive keeps one line open while BITCOIN is on screen; firmware issue #118)
    var live by mutableStateOf(false)
    var liveNote by mutableStateOf<String?>(null)

    val currencies = listOf("AUD", "USD", "EUR", "GBP", "CAD", "CHF", "JPY")

    // Concurrent: view() rebuilds and caches from background threads (live updates, sync) as well as the main thread.
    private val viewCache = java.util.concurrent.ConcurrentHashMap<String, Pair<WalletData, WalletView>>()
    private val viewOf = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** The wallet as the screens read it, worked out from its descriptor and stored transactions; cached. */
    fun view(w: BitcoinWallet): WalletView? {
        val cached = viewCache[w.id]
        // Identity, not structural: w.data is mutated in place, and comparing the maps structurally could race a
        // background mutation. walletChanged() drops the entry whenever the data changes, so identity is enough.
        if (cached != null && cached.first === w.data && viewOf[w.id] == w.descriptor) return cached.second
        val d = w.parsed ?: return null
        val v = WalletView(d, w.data)
        viewCache[w.id] = w.data to v
        viewOf[w.id] = w.descriptor
        return v
    }

    /** "A$1,234.56" for an amount of sats, or null with no currency or price yet. */
    fun fiat(sats: Long): String? {
        val p = price ?: return null
        if (currency.isEmpty()) return null
        val value = sats.toDouble() / 100_000_000 * p
        // As the iPhone app writes it: the phone's own way with a currency (A$761.50 where the dollar is not the phone's own).
        return runCatching {
            val f = java.text.NumberFormat.getCurrencyInstance()
            f.currency = java.util.Currency.getInstance(currency)
            f.maximumFractionDigits = if (currency == "JPY") 0 else 2
            f.minimumFractionDigits = f.maximumFractionDigits
            f.format(value)
        }.getOrNull()
    }

    private var loadedDemo: String? = null
    private var loaded = false

    fun reset() { wallets.clear(); open = null; infoFor = null; adding = false; finishing = null; currency = ""; price = null; priceProblem = null; server = null; viewCache.clear(); viewOf.clear(); loadedDemo = null }

    // ---- Adding wallets (from a scan or a paste)

    private fun newId(): String = "w" + System.currentTimeMillis().toString(36) + (wallets.size)

    /** Add a wallet for a descriptor, unless one with the same descriptor is already here. Returns it (new or existing). */
    fun add(name: String, d: Descriptor, ctx: Context?): BitcoinWallet {
        val text = d.textWithChecksum
        wallets.firstOrNull { it.descriptor == text }?.let { return it }
        val label = name.ifBlank { defaultName(d) }
        val w = BitcoinWallet(newId(), label, text)
        wallets.add(w)
        ctx?.let { persist(it) }
        return w
    }

    /** Add (or extend) an address-only wallet from a batch of numbered addresses the KEY sent. */
    fun addBatch(set: AddressSet, ctx: Context?): BitcoinWallet {
        // Merge into an existing private wallet with the same fingerprint, so re-scanning adds addresses.
        for (w in wallets) {
            val d = w.parsed ?: continue
            val held = d.addresses ?: continue
            if (held.fingerprint.contentEquals(set.fingerprint)) {
                held.merge(set)
                w.descriptor = Descriptor.addressOnly(held).textWithChecksum
                walletChanged(w)
                ctx?.let { persist(it) }
                return w
            }
        }
        return add("Favilla KEY", Descriptor.addressOnly(set), ctx)
    }

    /** Add a quantum vault from its public lock. */
    fun addVault(lock: VaultLock, ctx: Context?): BitcoinWallet =
        add("Vault ${lock.index}" + (if (lock.tagged) " (V2)" else ""), Descriptor.vault(lock), ctx)

    private fun defaultName(d: Descriptor): String = when {
        d.isVault -> "Vault ${d.vault?.index ?: 0}"
        d.isMultisig -> "Multisig ${d.threshold}-of-${d.keys.size}"
        else -> "Favilla KEY"
    }

    fun remove(w: BitcoinWallet, ctx: Context?) {
        wallets.remove(w); if (open?.id == w.id) open = null; viewCache.remove(w.id)
        ctx?.let { it.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove("data_${w.id}").apply(); persist(it) }
    }

    // ---- Persistence. The wallet (name + descriptor) and its last-read data (balances, transactions, histories)
    // are both kept, so a wallet shows its last-known balance and history at once on open, before the fresh read.
    // Not used while a demo is loaded.

    private const val PREFS = "favilla_btc"
    private const val SEP = "\u0001"

    fun ensureLoaded(ctx: Context) {
        if (loaded || loadedDemo != null) return
        loaded = true
        appContext = ctx.applicationContext
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        currency = p.getString("currency", "") ?: ""
        server = p.getString("server", "")?.takeIf { it.isNotBlank() }?.let { ElectrumServer.parse(it) }
        val saved = p.getString("wallets", "") ?: ""
        for (line in saved.split("\n")) {
            if (line.isBlank()) continue
            val f = line.split(SEP)
            if (f.size >= 3 && Descriptor.parse(f[2]) != null) {
                val w = BitcoinWallet(f[0], f[1], f[2])
                val flags = f.getOrNull(3) ?: ""
                w.registered = flags.contains('r')
                w.tested = if (flags.contains('t')) true else if (flags.contains('u')) false else null
                p.getString("data_${f[0]}", null)?.let { js -> runCatching { readData(js) }.getOrNull()?.let { w.data = it } }
                p.getString("vreq_${f[0]}", "")?.takeIf { it.isNotBlank() }?.let { runCatching { w.vaultRequest = it.unhex() } }
                p.getString("vtx_${f[0]}", "")?.takeIf { it.isNotBlank() }?.let { runCatching { w.vaultTx = it.unhex() } }
                wallets.add(w)
            }
        }
    }

    fun persist(ctx: Context) {
        if (loadedDemo != null) return
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val e = metaEdit(p)
        for (w in wallets) {
            e.putString("data_${w.id}", writeData(w.data))
            e.putString("vreq_${w.id}", w.vaultRequest?.hex() ?: "")
            e.putString("vtx_${w.id}", w.vaultTx?.hex() ?: "")
        }
        e.apply()
    }

    private fun metaEdit(p: android.content.SharedPreferences): android.content.SharedPreferences.Editor {
        // A fourth field holds the flags: r = added on its KEYs, t = tested on them, u = not tested yet.
        val lines = wallets.joinToString("\n") {
            val flags = (if (it.registered) "r" else "") + (when (it.tested) { true -> "t"; false -> "u"; null -> "" })
            "${it.id}$SEP${it.name.replace(SEP, " ").replace("\n", " ")}$SEP${it.descriptor}$SEP$flags"
        }
        val serverText = server?.let { (if (it.tls) "ssl://" else "tcp://") + it.host + ":" + it.port } ?: ""
        return p.edit().putString("wallets", lines).putString("currency", currency).putString("server", serverText)
    }

    /** Light save: the wallet names/descriptors, currency and server only (no transaction data). For rename and
     *  other metadata changes, so typing a name does not re-serialize every wallet's data on each keystroke. */
    fun persistMeta(ctx: Context) { if (loadedDemo == null) metaEdit(ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)).apply() }

    /** Keep a vault's found request, and persist it: the KEY's never-twice record is of this exact request, so the
     *  same one must be shown again and no other searched for while it stands. */
    fun keepVaultRequest(w: BitcoinWallet, req: ByteArray) { w.vaultRequest = req; walletChanged(w); persistNow() }
    fun keepVaultTx(w: BitcoinWallet, tx: ByteArray) { w.vaultTx = tx; walletChanged(w); persistNow() }
    fun keepVaultRequestClear(w: BitcoinWallet) { w.vaultRequest = null; w.vaultTx = null; walletChanged(w); persistNow() }

    /** The last-read wallet data as JSON (org.json is built into Android). Raw transactions are hex, so no escaping worries. */
    private fun writeData(d: WalletData): String {
        val o = org.json.JSONObject()
        o.put("tip", d.tip).put("receiveUsed", d.receiveUsed).put("changeUsed", d.changeUsed).put("syncedAt", d.syncedAt)
        val txs = org.json.JSONObject()
        for ((id, st) in d.txs) txs.put(id, org.json.JSONObject().put("raw", st.raw).put("height", st.height))
        o.put("txs", txs)
        val times = org.json.JSONObject()
        for ((h, t) in d.times) times.put(h.toString(), t)
        o.put("times", times)
        d.histories?.let { hs ->
            val histories = org.json.JSONObject()
            for ((script, one) in hs) { val m = org.json.JSONObject(); for ((id, h) in one) m.put(id, h); histories.put(script, m) }
            o.put("histories", histories)
        }
        return o.toString()
    }

    private fun readData(js: String): WalletData {
        val o = org.json.JSONObject(js)
        val d = WalletData()
        d.tip = o.optInt("tip"); d.receiveUsed = o.optInt("receiveUsed"); d.changeUsed = o.optInt("changeUsed"); d.syncedAt = o.optInt("syncedAt")
        val txs = o.optJSONObject("txs"); if (txs != null) for (id in txs.keys()) { val st = txs.getJSONObject(id); d.txs[id] = WalletData.StoredTx(st.getString("raw"), st.getInt("height")) }
        val times = o.optJSONObject("times"); if (times != null) for (h in times.keys()) d.times[h.toInt()] = times.getInt(h)
        val histories = o.optJSONObject("histories")
        if (histories != null) {
            val hs = HashMap<String, Map<String, Int>>()
            for (script in histories.keys()) { val m = histories.getJSONObject(script); val one = HashMap<String, Int>(); for (id in m.keys()) one[id] = m.getInt(id); hs[script] = one }
            d.histories = hs
        }
        return d
    }

    fun setCurrency(value: String, ctx: Context) { currency = value; price = null; priceProblem = null; persistMeta(ctx); refreshPrice(force = true) }

    /** Choose the owner's own server, or null to go back to the public ones. */
    fun setServer(s: ElectrumServer?, ctx: Context) { server = s; persistMeta(ctx); syncError = null; syncNote = null }

    /** The owner said each KEY has registered this multisig wallet. */
    fun setRegistered(w: BitcoinWallet, ctx: Context) { w.registered = true; persistMeta(ctx); rev++ }
    /** Step 4 of the guided multisig setup: each KEY has said "It matches" (true), or not yet (false). */
    fun setTested(w: BitcoinWallet, yes: Boolean, ctx: Context) { w.tested = yes; persistMeta(ctx); rev++ }

    /** Rename a wallet (blank keeps the old name). */
    fun rename(w: BitcoinWallet, name: String, ctx: Context) { val t = name.trim(); if (t.isNotEmpty()) { w.name = t; persistMeta(ctx) } }

    // ---- Price (mempool.space's public list), only when a currency is chosen, at most every ten minutes.
    // The request names no wallet and no address: the site sees only that this phone asked for the price.

    private val http by lazy { OkHttpClient.Builder().callTimeout(10, TimeUnit.SECONDS).build() }
    private var priceAt = 0L

    fun refreshPrice(force: Boolean = false) {
        if (loadedDemo != null || currency.isEmpty()) return      // a demo sets its own price in loadDemo
        val now = System.currentTimeMillis()
        if (!force && price != null && now - priceAt < 600_000) return
        scope.launch(Dispatchers.IO) {
            try {
                val req = Request.Builder().url("https://mempool.space/api/v1/prices").build()
                http.newCall(req).execute().use { resp ->
                    val body = resp.body?.string()
                    if (resp.isSuccessful && body != null) {
                        val v = org.json.JSONObject(body).optDouble(currency, 0.0)
                        if (v > 0) { price = v; priceAt = now; priceProblem = null }
                        else priceProblem = "No price for $currency right now."
                    } else priceProblem = "Couldn't reach the price list."
                }
            } catch (_: Exception) { priceProblem = "Couldn't reach the price list." }
        }
    }

    // ---- Sync: read the open wallet from an Electrum server (the owner's own later; public ones for now)

    var syncBusy by mutableStateOf(false)
    var syncNote by mutableStateOf<String?>(null)
    var syncError by mutableStateOf<String?>(null)
    /** Behind the error line: each server tried and why it failed, then what the phone says of its network. */
    var syncReasons by mutableStateOf<List<String>>(emptyList())
    /** Fee rates in sat/vB for next block / within the hour / today / no hurry, from the last read. */
    var rates by mutableStateOf(listOf(2.0, 2.0, 2.0, 1.0))
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private var syncJob: Job? = null

    /** Send a finished transaction through the first public server that answers; returns its id, or throws. */
    suspend fun broadcast(tx: io.favillakey.protocol.BitcoinTx): String {
        var lastErr = "no server answered"
        for (server in serversToTry()) {
            var conn: ElectrumConnection? = null
            try {
                conn = ElectrumConnection(server, appContext ?: throw ElectrumFailure("no context"))
                conn.open()
                val id = WalletSync.broadcast(tx, conn)
                conn.close(); return id
            } catch (e: Exception) {
                lastErr = (e as? ElectrumFailure)?.text ?: e.message ?: "failed"; runCatching { conn?.close() }
            }
        }
        throw ElectrumFailure(lastErr)
    }

    /** The app context, kept from the first sync so broadcast can open a connection without a composable. */
    private var appContext: Context? = null

    /** Read the open wallet from the first public server that answers. The server sees the wallet's addresses. */
    fun syncOpen(ctx: Context) {
        val w = open ?: return
        if (loadedDemo != null || syncBusy) return
        val d = w.parsed ?: return
        appContext = ctx.applicationContext
        syncJob?.cancel()
        syncBusy = true; syncError = null; syncReasons = emptyList(); syncNote = "Starting…"
        syncJob = scope.launch {
            // No internet: say so at once, and try no server.
            if (NetState.offline(ctx)) { syncError = NetState.OFFLINE; syncNote = null; syncBusy = false; return@launch }
            var lastErr: String? = null
            val why = ArrayList<String>()
            for (server in serversToTry()) {
                var conn: ElectrumConnection? = null
                try {
                    syncNote = "Connecting to ${server.host}…"
                    conn = ElectrumConnection(server, ctx)
                    conn.open()
                    syncNote = "Reading from ${server.host}…"
                    // A static note, not the per-address progress: updating it per address recomposed the whole page.
                    WalletSync.sync(d, w.data, conn, now = (System.currentTimeMillis() / 1000).toInt()) {}
                    runCatching { rates = WalletSync.feeRates(conn) }
                    walletChanged(w)                       // rebuild the view off this background thread and signal the change
                    persistNow()                           // keep the on-disk cache current
                    syncNote = "Synced via ${server.host}" + (if (conn.pinned) " · pinned certificate" else "")
                    conn.close(); syncBusy = false
                    return@launch
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    lastErr = (e as? ElectrumFailure)?.text ?: io.favillakey.protocol.Dial.reason(e)
                    why.add("${server.host}: $lastErr")
                    runCatching { conn?.close() }
                }
            }
            if (NetState.offline(ctx)) { syncReasons = emptyList(); syncError = NetState.OFFLINE; syncNote = null; syncBusy = false; return@launch }
            val all = why.map { it.substringAfter(": ") }.distinct()
            NetState.note(ctx).takeIf { it.isNotEmpty() }?.let { why.add(it) }
            syncReasons = why
            syncError = when {
                why.isEmpty() -> "Couldn't reach a server: no answer"
                all.size == 1 && why.size > 2 -> "Couldn't reach a server. Every one failed the same way: ${all[0]}. Tap for each."
                else -> "Couldn't reach a server: ${lastErr ?: "no answer"}. Tap for each."
            }
            syncNote = null; syncBusy = false
        }
    }

    /** Write the current wallet data to the on-disk cache, using the app context kept from the first sync. */
    fun persistNow() { appContext?.let { runCatching { persist(it) } } }

    /** Called when a wallet is closed, so a stale status line does not carry to the next one. */
    fun clearSyncStatus() { syncJob?.cancel(); syncBusy = false; syncNote = null; syncError = null; syncReasons = emptyList() }

    /** Read every wallet once from a server (for the background check). Returns the names of wallets whose balance
     *  changed. No UI state is touched; the data is persisted. Never names an amount to the caller. */
    suspend fun backgroundCheck(ctx: Context): List<String> {
        ensureLoaded(ctx)
        if (wallets.isEmpty()) return emptyList()
        val changed = ArrayList<String>()
        val now = (System.currentTimeMillis() / 1000).toInt()
        for (w in wallets.toList()) {
            val d = w.parsed ?: continue
            val before = WalletView(d, w.data).balance
            var conn: ElectrumConnection? = null
            for (server in serversToTry()) {
                try {
                    conn = ElectrumConnection(server, ctx); conn.open()
                    WalletSync.sync(d, w.data, conn, now) {}
                    conn.close(); conn = null
                    break
                } catch (_: Exception) { runCatching { conn?.close() }; conn = null }
            }
            viewCache.remove(w.id)
            if (WalletView(d, w.data).balance != before) changed.add(w.name)
        }
        persistNow()
        return changed
    }

    /** Sample wallets for the screenshots (public BIP-39 test vectors: never fund these). Mirrors iOS BitcoinDemo. */
    fun loadDemo(mode: String) {
        if (loadedDemo == mode) return
        reset(); loadedDemo = mode
        currency = "AUD"; price = 152_300.0; rates = listOf(5.0, 5.0, 3.0, 1.0)   // sample figures, not real ones
        val d = Descriptor.parse(single) ?: return
        val data = WalletData().apply { tip = 926_010 }
        fun fund(index: Long, value: Long, height: Int, salt: Byte): ByteArray {
            val t = BitcoinTx()
            t.inputs.add(TxIn(ByteArray(32) { salt }, 0))
            t.outputs.add(TxOut(value, d.scriptPubKey(false, index) ?: ByteArray(0)))
            data.txs[t.txid] = WalletData.StoredTx(t.serialized().hex(), height)
            if (height > 0) data.times[height] = 1_795_300_000 + (height - 925_000) * 600
            return t.txidWire
        }
        fund(0, 1_250_000, 925_100, 1); fund(1, 310_000, 925_640, 2); fund(2, 84_000, 926_004, 3); fund(3, 42_000, 0, 4)
        // Address 5 was paid, spent from, then paid again: that last coin sits behind a public key the chain has seen.
        val first = fund(4, 200_000, 925_200, 5)
        val out = BitcoinTx()
        out.inputs.add(TxIn(first, 0))
        out.outputs.add(TxOut(199_000, byteArrayOf(0x00, 0x14) + ByteArray(20) { 0x5a }))
        data.txs[out.txid] = WalletData.StoredTx(out.serialized().hex(), 925_300)
        data.times[925_300] = 1_795_300_000 + 300 * 600
        fund(4, 95_000, 925_900, 6)
        data.receiveUsed = 5
        data.syncedAt = 1_795_910_000
        val single = BitcoinWallet("demo-single", "Favilla KEY", d.textWithChecksum, data)
        // "My multisig", 2 of 3, as the approved pictures show it under the single-sig wallet.
        val keys = multisigKeys.mapNotNull { io.favillakey.protocol.DescriptorKey.parse(it) }
        val multi = if (keys.size == 3) BitcoinWallet("demo-multi", "My multisig", Descriptor.multisig(2, keys).textWithChecksum,
            WalletData().apply { tip = 926_010; syncedAt = 1_795_910_000 }, registered = true, tested = if (mode == "btc-multisig-untested") false else null) else null
        // The multisig first where the sample run is about it (the wallet page opens the first wallet).
        if (mode == "btc-multisig-untested" && multi != null) { wallets.add(multi); wallets.add(single) }
        else { wallets.add(single); multi?.let { wallets.add(it) } }
        if (mode.startsWith("btc-wallet") || mode.startsWith("btc-receive") || mode.startsWith("btc-send") || mode == "btc-multisig-untested") open = wallets.first()
        if (mode == "btc-wallet-info") infoFor = wallets.first()
        if (mode != "btc-multisig-untested" && (mode.startsWith("btc-add") || mode.startsWith("btc-scan") || mode == "btc-info" || mode.startsWith("btc-multisig"))) adding = true
    }

    /** Three keys for the sample multisig (the multisig keys of three public BIP-39 test vectors): never fund it. */
    val multisigKeys: List<String> = listOf(
        "[73c5da0a/48h/0h/0h/2h]xpub6DkFAXWQ2dHxq2vatrt9qyA3bXYU4ToWQwCHbf5XB2mSTexcHZCeKS1VZYcPoBd5X8yVcbXFHJR9R8UCVpt82VX1VhR28mCyxUFL4r6KFrf",
        "[b8688df1/48h/0h/0h/2h]xpub6FQya7zGhR92kacYsNnjreouvnHJMpXYsUXnW6NJJAJRCKsa26TzDy4LdnGhEurr3d6y1J8PJ7EEMKQp74XTqYvmGJNogYXSKDszYHtF8mX",
        "[3f635a63/48h/0h/0h/2h]xpub6FHZCoNb3tg3o1GAJQxSwgFNF8mLRtTk2GgkF7n5rwzoxBhUEdFWa8cyZRHqytAzKZWsKz8627cQEMCCfR5GDSv6yXegqirpgDUX41Pxybr",
    )

    /** The public BIP-39 test vector wallet (same string as the iPhone app's BitcoinDemo.single). */
    const val single = "wpkh([73c5da0a/84h/0h/0h]xpub6CatWdiZiodmUeTDp8LT5or8nmbKNcuyvz7WyksVFkKB4RHwCD3XyuvPEbvqAQY3rAPshWcMLoP2fMFMKHPJ4ZeZXYVUhLv1VMrjPC7PW6V/<0;1>/*)"
}
