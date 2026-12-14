// BtcSync.kt - what the wallet knows from the network: its transactions, read
// from an Electrum server the way Sparrow reads them, and what follows from them
// (balance, coins, history, the next unused address). No networking here: the
// connection is an ElectrumTransport (the app's TLS socket, or a pretend server
// in the tests). Twin of favilla-ios BitcoinCore/Sources/FavillaBitcoin/Sync.swift.
package io.favillakey.protocol

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToLong

interface ElectrumTransport {
    /** One JSON-RPC call; the "result" value, or a thrown ElectrumFailure. */
    suspend fun call(method: String, params: List<Any?>): Any?
}

class ElectrumFailure(val text: String) : Exception(text)

/** What is kept between launches: the wallet's transactions as the server gave them. Public data, kept on this phone only. */
data class WalletData(
    var txs: MutableMap<String, StoredTx> = HashMap(),      // by txid
    var times: MutableMap<Int, Int> = HashMap(),            // block height -> Unix time
    var tip: Int = 0,
    var receiveUsed: Int = 0,                               // one past the highest receive index seen on chain
    var changeUsed: Int = 0,
    var syncedAt: Int = 0,
    /** Each watched script's history as the server last gave it (Electrum script hash -> txid -> height), so a
     *  change to one address is read alone (live updates, firmware issue #118). Null until the first full read. */
    var histories: MutableMap<String, Map<String, Int>>? = null,
) {
    data class StoredTx(var raw: String, var height: Int)
}

object WalletSync {
    const val GAP = 20

    /** The protocol's opening line; a server that does not speak 1.4 is refused. */
    suspend fun handshake(t: ElectrumTransport) { t.call("server.version", listOf("Favilla", "1.4")) }

    /** Read the wallet's history and transactions into `data`. Every transaction is checked against its id. */
    suspend fun sync(d: Descriptor, data: WalletData, t: ElectrumTransport, now: Int = (System.currentTimeMillis() / 1000).toInt(), progress: (String) -> Unit = {}) {
        (t.call("blockchain.headers.subscribe", emptyList()) as? Map<*, *>)?.get("height")?.let { if (it is Int) data.tip = it }
        val histories = HashMap<String, Map<String, Int>>()
        for (change in listOf(false, true)) {
            var used = 0
            val set = d.addresses
            if (set != null) {
                // An address-only wallet (firmware issue #119): every address the phone holds is checked, with no
                // stop after a run of unused ones. Any wallet with the key (or this app's own fee bump) may have
                // put change on any of them.
                val held = (if (change) set.change else set.receive).keys.sorted()
                var at = 0
                while (at < held.size) {
                    val part = held.subList(at, minOf(at + 24, held.size))
                    progress("Checking ${if (change) "change address" else "address"} ${at + part.size} of ${held.size}")
                    val hashes = part.mapNotNull { d.scriptPubKey(change, it)?.let { s -> Script.electrumHash(s) } }
                    if (hashes.size != part.size) throw ElectrumFailure("An address couldn't be read.")
                    val answers = many(t, "blockchain.scripthash.get_history", hashes)
                    for ((k, answer) in answers.withIndex()) {
                        val one = history(answer)
                        if (one.isNotEmpty()) { used = max(used, part[k].toInt() + 1); histories[hashes[k]] = one }
                    }
                    at += part.size
                }
            } else {
                var i = 0; var quiet = 0
                while (quiet < GAP && i < 5000) {
                    val spk = d.scriptPubKey(change, i.toLong())
                    if (spk == null) { if (d.isVault) break else throw ElectrumFailure("An address couldn't be derived.") }
                    progress(if (change) "Checking change address ${i + 1}" else "Checking address ${i + 1}")
                    val hash = Script.electrumHash(spk)
                    val one = history(t.call("blockchain.scripthash.get_history", listOf(hash)))
                    if (one.isEmpty()) quiet += 1 else { quiet = 0; used = i + 1; histories[hash] = one }
                    i += 1
                }
            }
            if (change) data.changeUsed = max(used, 0) else data.receiveUsed = max(used, 0)
        }
        data.histories = histories
        reconcile(data, t, progress)
        data.syncedAt = now
    }

    /** The same call for several parameters at once on the one connection, answers in the order asked. */
    internal suspend fun many(t: ElectrumTransport, method: String, params: List<String>): List<Any?> = coroutineScope {
        params.map { p -> async { t.call(method, listOf(p)) } }.awaitAll()
    }

    /** The addresses the wallet counts as its own on a chain, by number. An address-only wallet: every one the
     *  phone holds (firmware issue #119). Any other: the used ones and the gap past them. */
    fun indices(d: Descriptor, data: WalletData, change: Boolean): List<Long> {
        val set = d.addresses
        if (set != null) return (if (change) set.change else set.receive).keys.sorted()
        return (0 until ((if (change) data.changeUsed else data.receiveUsed) + GAP)).map { it.toLong() }
    }

    /** A server's history answer as txid -> height (0 while not in a block). */
    @Suppress("UNCHECKED_CAST")
    internal fun history(answer: Any?): Map<String, Int> {
        val one = HashMap<String, Int>()
        val list = answer as? List<*> ?: return one
        for (e in list) {
            val m = e as? Map<*, *> ?: continue
            val id = m["tx_hash"] as? String ?: continue
            one[id.lowercase()] = max(0, (m["height"] as? Int) ?: 0)
        }
        return one
    }

    /** Bring the kept transactions in line with the histories: read the new ones (each checked against its id),
     *  take the heights, drop what no history lists any more (replaced, or gone from the mempool), and block times. */
    internal suspend fun reconcile(data: WalletData, t: ElectrumTransport, progress: (String) -> Unit = {}) {
        val seen = HashMap<String, Int>()
        for ((_, one) in data.histories ?: emptyMap()) for ((id, height) in one) seen[id] = max(seen[id] ?: 0, height)
        for ((id, height) in seen) {
            val have = data.txs[id]
            if (have != null) { if (have.height != height) { have.height = height; data.txs[id] = have }; continue }
            progress("Reading transaction ${id.take(8)}")
            val hex = t.call("blockchain.transaction.get", listOf(id)) as? String
            val raw = hex?.let { runCatching { it.unhex() }.getOrNull() }
            if (hex == null || raw == null || BitcoinTx.parse(raw)?.txid != id)
                throw ElectrumFailure("The server sent a transaction that doesn't match its id. Nothing from it was kept.")
            data.txs[id] = WalletData.StoredTx(hex, height)
        }
        for (id in data.txs.keys.toList()) if (seen[id] == null) data.txs.remove(id)
        for (height in data.txs.values.map { it.height }.toSet()) {
            if (height > 0 && data.times[height] == null) {
                val hex = t.call("blockchain.block.header", listOf(height)) as? String
                val h = hex?.let { runCatching { it.unhex() }.getOrNull() }
                if (h != null && h.size == 80) data.times[height] = h.u8(68) or (h.u8(69) shl 8) or (h.u8(70) shl 16) or (h.u8(71) shl 24)
            }
        }
    }

    // MARK: Live updates (firmware issue #118): the server says when a watched address changes

    data class Watch(val hash: String, val change: Boolean, val index: Int)

    /** Every script the wallet watches, as Electrum script hashes with where each sits. */
    fun watched(d: Descriptor, data: WalletData): List<Watch> {
        val out = ArrayList<Watch>()
        for (change in listOf(false, true)) {
            for (i in indices(d, data, change)) {
                val spk = d.scriptPubKey(change, i) ?: break
                out.add(Watch(Script.electrumHash(spk), change, i.toInt()))
            }
        }
        return out
    }

    /** Ask the server to say when any watched script changes. Returns each script's status now ("" for none). */
    suspend fun subscribe(d: Descriptor, data: WalletData, t: ElectrumTransport): Map<String, String> {
        val status = HashMap<String, String>()
        val hashes = watched(d, data).map { it.hash }
        var at = 0
        while (at < hashes.size) {
            val part = hashes.subList(at, minOf(at + 24, hashes.size))
            val answers = many(t, "blockchain.scripthash.subscribe", part)
            for ((k, answer) in answers.withIndex()) status[part[k]] = answer as? String ?: ""
            at += part.size
        }
        return status
    }

    /** One watched script changed: read its history alone and bring the wallet in line. Returns true when the
     *  wallet now has addresses to watch that it did not before, or has never had a full read. */
    suspend fun refresh(d: Descriptor, data: WalletData, scripthash: String, t: ElectrumTransport): Boolean {
        if (data.histories == null) return true
        val at = watched(d, data).firstOrNull { it.hash == scripthash } ?: return true
        val one = history(t.call("blockchain.scripthash.get_history", listOf(scripthash)))
        if (one.isEmpty()) data.histories?.remove(scripthash) else data.histories?.put(scripthash, one)
        reconcile(data, t)
        var grew = false
        if (one.isNotEmpty()) {
            if (at.change) { if (at.index + 1 > data.changeUsed) { data.changeUsed = at.index + 1; grew = true } }
            else if (at.index + 1 > data.receiveUsed) { data.receiveUsed = at.index + 1; grew = true }
        }
        // An address-only wallet already watches every address it holds: there is nothing wider to watch.
        return grew && d.addresses == null
    }

    /** A new block: the tip moves, so every confirmation count does. */
    fun newTip(data: WalletData, height: Int) { if (height > data.tip) data.tip = height }

    data class News(val arrived: List<String>, val confirmed: List<String>, val gone: List<String>)

    /** What changed between two states of a wallet, for the page and the notification. */
    fun news(d: Descriptor, before: WalletData, after: WalletData): News {
        val a = WalletView(d, before); val b = WalletView(d, after)
        val was = a.rows.associateBy { it.txid }
        val now = b.rows.associateBy { it.txid }
        val arrived = b.rows.filter { was[it.txid] == null && it.delta > 0 }.map { it.txid }
        val confirmed = b.rows.filter { it.height > 0 && was[it.txid]?.height == 0 }.map { it.txid }
        val gone = a.rows.filter { it.height == 0 && now[it.txid] == null }.map { it.txid }
        return News(arrived, confirmed, gone)
    }

    /** Fee rates in sat/vB for "next block", "within the hour", "today", "no hurry". Never under 1. */
    suspend fun feeRates(t: ElectrumTransport): List<Double> {
        val out = ArrayList<Double>()
        for (blocks in listOf(1, 6, 36, 144)) {
            val v = (runCatching { t.call("blockchain.estimatefee", listOf(blocks)) }.getOrNull() as? Double) ?: -1.0
            // BTC per kB -> sat per vB, rounded up (after trimming the float noise a decimal like 0.00012 carries)
            out.add(if (v > 0) max(1.0, ceil((v * 100_000 * 1000).roundToLong() / 1000.0)) else -1.0)
        }
        // A server with no estimate for a target: use the nearest faster one that has it, else the nearest slower, else 1.
        for (i in out.indices) if (out[i] < 0) out[i] = if (i > 0) out[i - 1] else (out.firstOrNull { it > 0 } ?: 1.0)
        for (i in 1 until out.size) if (out[i] > out[i - 1]) out[i] = out[i - 1]
        return out
    }

    /** Send a finished transaction. Returns its id; the server's refusal is thrown in its own words. */
    suspend fun broadcast(tx: BitcoinTx, t: ElectrumTransport): String {
        val id = t.call("blockchain.transaction.broadcast", listOf(tx.serialized().hex())) as? String
            ?: throw ElectrumFailure("The server didn't confirm the transaction.")
        if (id.lowercase() != tx.txid) throw ElectrumFailure("The server answered with a different transaction id.")
        return id
    }
}

/** The wallet as the screens show it, worked out from the descriptor and the stored transactions. */
class WalletView(d: Descriptor, data: WalletData) {
    data class Row(
        val txid: String,
        val delta: Long,            // sats in (+) or out (-), the fee included when the wallet paid it
        val fee: Long?,             // known when every input is the wallet's
        val height: Int,            // 0 while unconfirmed
        val time: Int?,
        val confirmations: Int,
        /** An address-only wallet's own payment with two or more outputs and none of them to a held address. */
        val changeNotHeld: Boolean = false,
    )

    val rows = ArrayList<Row>()            // newest first
    val coins = ArrayList<Coin>()
    var balance = 0L
    var unconfirmed = 0L                   // the part of the balance not in a block yet (can be negative while a spend is pending)
    var nextReceive = 0L
    var nextChange = 0L
    /** The wallet's addresses that have been spent from ("0/7" receive 7, "1/2" change 2). */
    val spentFrom = HashSet<String>()

    val exposedCoins: List<Coin> get() = coins.filter { it.exposed }
    fun isSpentFrom(change: Boolean, index: Long): Boolean = spentFrom.contains(addressKey(change, index))

    init {
        nextReceive = data.receiveUsed.toLong(); nextChange = data.changeUsed.toLong()
        val mine = HashMap<String, Pair<Boolean, Long>>()
        for (change in listOf(false, true)) {
            for (i in WalletSync.indices(d, data, change)) d.scriptPubKey(change, i)?.let { mine[it.hex()] = change to i }
        }
        val txs = HashMap<String, Triple<BitcoinTx, Int, ByteArray>>()
        for ((id, st) in data.txs) {
            val raw = runCatching { st.raw.unhex() }.getOrNull() ?: continue
            val tx = BitcoinTx.parse(raw) ?: continue
            txs[id] = Triple(tx, st.height, raw)
        }
        val spent = HashSet<String>()
        for ((_, e) in txs) {
            for (i in e.first.inputs) {
                spent.add("${i.prevTxidHex}:${i.vout}")
                // A spend of one of our own outputs: its address's key is public from here on.
                val prev = txs[i.prevTxidHex]
                if (prev != null && i.vout < prev.first.outputs.size) {
                    mine[prev.first.outputs[i.vout.toInt()].script.hex()]?.let { spentFrom.add(addressKey(it.first, it.second)) }
                }
            }
        }
        for ((id, e) in txs) {
            var received = 0L; var sentFromUs = 0L; var allOurs = true; var inputTotal = 0L
            for ((n, o) in e.first.outputs.withIndex()) {
                val m = mine[o.script.hex()] ?: continue
                received += o.value
                if (!spent.contains("$id:$n")) {
                    val coin = Coin(id, n.toLong(), o.value, m.first, m.second, e.second, e.third)
                    coin.exposed = spentFrom.contains(addressKey(m.first, m.second))
                    coins.add(coin)
                }
            }
            for (i in e.first.inputs) {
                val prev = txs[i.prevTxidHex]
                if (prev != null && i.vout < prev.first.outputs.size) {
                    val o = prev.first.outputs[i.vout.toInt()]
                    inputTotal += o.value
                    if (mine[o.script.hex()] != null) sentFromUs += o.value else allOurs = false
                } else allOurs = false
            }
            val outTotal = e.first.outputs.sumOf { it.value }
            val fee: Long? = if (allOurs && e.first.inputs.isNotEmpty() && inputTotal >= outTotal) inputTotal - outTotal else null
            val row = Row(
                id, received - sentFromUs, fee, e.second, data.times[e.second],
                if (e.second > 0 && data.tip >= e.second) data.tip - e.second + 1 else 0,
                d.isAddressOnly && allOurs && sentFromUs > 0 && received == 0L && e.first.outputs.size >= 2,
            )
            rows.add(row)
        }
        rows.sortWith(Comparator { a, b ->
            if ((a.height == 0) != (b.height == 0)) return@Comparator if (a.height == 0) -1 else 1
            if (a.height != b.height) return@Comparator b.height - a.height
            a.txid.compareTo(b.txid)
        })
        coins.sortWith(Comparator { x, y ->
            val hx = if (x.height == 0) Int.MAX_VALUE else x.height
            val hy = if (y.height == 0) Int.MAX_VALUE else y.height
            if (hx != hy) return@Comparator hy - hx
            if (x.txid != y.txid) return@Comparator y.txid.compareTo(x.txid)
            (y.vout - x.vout).let { if (it > 0) 1 else if (it < 0) -1 else 0 }
        })
        balance = coins.sumOf { it.value }
        unconfirmed = rows.filter { it.height == 0 }.sumOf { it.delta }
    }

    companion object {
        fun addressKey(change: Boolean, index: Long): String = "${if (change) 1 else 0}/$index"
    }
}

/** Amounts as the screens write them. */
object Amount {
    /** "0.00150000" from 150000. */
    fun btc(sats: Long): String = "%d.%08d".format(sats / 100_000_000, sats % 100_000_000)

    /** "150 000" from 150000. */
    fun sats(v: Long): String {
        var s = v.toString(); var out = ""
        while (s.length > 3) { out = " " + s.takeLast(3) + out; s = s.dropLast(3) }
        return s + out
    }

    /** Reads "0.0015", "0,0015" (BTC) into sats; null when it is not an amount or has more than 8 decimals. */
    fun parseBTC(text: String): Long? {
        val t = text.trim().replace(",", ".")
        if (t.isEmpty()) return null
        val parts = t.split(".")
        if (parts.size > 2) return null
        val whole = (if (parts[0].isEmpty()) "0" else parts[0]).toLongOrNull() ?: return null
        if (whole > 21_000_000) return null
        var frac = if (parts.size == 2) parts[1] else ""
        if (frac.length > 8 || !frac.all { it in '0'..'9' }) return null
        while (frac.length < 8) frac += "0"
        val f = frac.ifEmpty { "0" }.toLongOrNull() ?: return null
        return whole * 100_000_000 + f
    }
}
