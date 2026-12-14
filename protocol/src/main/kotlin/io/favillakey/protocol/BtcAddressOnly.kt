// BtcAddressOnly.kt - a wallet that holds numbered addresses from the KEY
// instead of the account's xpub (firmware issue #113, docs/ADDRESS_ONLY_WALLET).
// The Kotlin twin of BitcoinCore's AddressOnly.swift. A batch gives away only
// its own addresses; a public key first appears when its coin is spent.
//
// FVAB v1, little-endian:
//   "FVAB" | version 1 | network 0 | script 1 (P2WPKH m/84'/0'/0') | 0
//   | master fingerprint 4 | segment count 1
//   per segment: chain 1 | first index 4 | count 2 | count x 20-byte HASH160
package io.favillakey.protocol

class AddressSet(var fingerprint: ByteArray) {
    val receive = HashMap<Long, ByteArray>()   // index -> 20-byte witness program
    val change = HashMap<Long, ByteArray>()

    sealed class Problem(msg: String) : Exception(msg) {
        object NotABatch : Problem("not a batch")
        object Version : Problem("version")
        object Network : Problem("network")
        object Script : Problem("script")
        object CutShort : Problem("cut short")
        object BytesLeftOver : Problem("bytes left over")
        object OtherKey : Problem("a batch from another KEY")
        class Conflict(val change: Boolean, val index: Long) : Problem("conflict")
    }

    fun program(change: Boolean, index: Long): ByteArray? = if (change) this.change[index] else receive[index]

    fun merge(other: AddressSet) {
        if (!other.fingerprint.contentEquals(fingerprint)) throw Problem.OtherKey
        for ((i, p) in other.receive) receive[i]?.let { if (!it.contentEquals(p)) throw Problem.Conflict(false, i) }
        for ((i, p) in other.change) change[i]?.let { if (!it.contentEquals(p)) throw Problem.Conflict(true, i) }
        for ((i, p) in other.receive) if (receive[i] == null) receive[i] = p
        for ((i, p) in other.change) if (change[i] == null) change[i] = p
    }

    /** The same content as one batch, consecutive numbers run together. */
    fun serialized(): ByteArray {
        val segments = ArrayList<ByteArray>()
        for ((chain, table) in listOf(0 to receive, 1 to change)) {
            val sorted = table.keys.sorted()
            var k = 0
            while (k < sorted.size) {
                var end = k
                while (end + 1 < sorted.size && sorted[end + 1] == sorted[end] + 1 && end + 1 - k < 0xFFFF) end++
                val s = Buf(); s.bytes(byteArrayOf(chain.toByte())); s.le(sorted[k], 4); s.le((end - k + 1).toLong(), 2)
                for (j in k..end) s.bytes(table[sorted[j]] ?: ByteArray(20))
                segments.add(s.toByteArray()); k = end + 1
            }
        }
        val d = Buf()
        d.bytes("FVAB".toByteArray(Charsets.US_ASCII)); d.bytes(byteArrayOf(1, 0, 1, 0)); d.bytes(fingerprint)
        d.bytes(byteArrayOf(minOf(segments.size, 255).toByte()))
        for (s in segments.take(255)) d.bytes(s)
        return d.toByteArray()
    }

    /** The first batch this wallet does not hold whole. */
    val nextBatch: Long get() {
        var k = 0L
        while (k < 10_000_000 && receive[k * RECEIVE_PER_BATCH] != null && receive[k * RECEIVE_PER_BATCH + RECEIVE_PER_BATCH - 1] != null &&
            change[k * CHANGE_PER_BATCH] != null && change[k * CHANGE_PER_BATCH + CHANGE_PER_BATCH - 1] != null) k++
        return k
    }

    /** Addresses held from this number on, with no gap. */
    fun unused(change: Boolean, from: Long): Int {
        val table = if (change) this.change else receive
        var n = 0; var i = from
        while (table[i] != null) { n++; i++ }
        return n
    }

    companion object {
        const val RECEIVE_PER_BATCH = 100L
        const val CHANGE_PER_BATCH = 20L
        const val LOW_RECEIVE = 20
        const val LOW_CHANGE = 5

        /** Read a batch. Anything the format does not allow refuses the whole batch. */
        fun fvab(raw: ByteArray): AddressSet {
            val r = ByteReader(raw)
            if (!(r.take(4)?.contentEquals("FVAB".toByteArray(Charsets.US_ASCII)) ?: false)) throw Problem.NotABatch
            val head = r.take(4) ?: throw Problem.CutShort
            if (head.size != 4) throw Problem.CutShort
            if (head[0].toInt() != 1) throw Problem.Version
            if (head[1].toInt() != 0) throw Problem.Network
            if (head[2].toInt() != 1) throw Problem.Script
            val fp = r.take(4) ?: throw Problem.CutShort
            if (fp.size != 4) throw Problem.CutShort
            val segments = r.le(1) ?: throw Problem.CutShort
            val set = AddressSet(fp)
            for (seg in 0 until segments) {
                val chain = r.le(1) ?: throw Problem.CutShort
                val first = r.le(4) ?: throw Problem.CutShort
                val count = r.le(2) ?: throw Problem.CutShort
                if (chain > 1) throw Problem.NotABatch
                if (first + count > 0x80000000L) throw Problem.NotABatch
                for (n in 0 until count) {
                    val program = r.take(20) ?: throw Problem.CutShort
                    if (program.size != 20) throw Problem.CutShort
                    val index = first + n
                    val table = if (chain == 1L) set.change else set.receive
                    table[index]?.let { if (!it.contentEquals(program)) throw Problem.Conflict(chain == 1L, index) }
                    table[index] = program
                }
            }
            if (!r.atEnd) throw Problem.BytesLeftOver
            return set
        }
    }
}

/** The KEY's own pointer to an address it should derive itself, for an input
 *  with no BIP32_DERIVATION record: proprietary key FC 07 "FAVILLA" 01, value
 *  fingerprint | chain u32 LE | index u32 LE. */
object FavillaHint {
    val key: ByteArray = byteArrayOf(0xFC.toByte(), 0x07) + "FAVILLA".toByteArray(Charsets.US_ASCII) + byteArrayOf(0x01)
    fun value(fingerprint: ByteArray, change: Boolean, index: Long): ByteArray {
        val b = Buf(); b.bytes(fingerprint); b.le(if (change) 1 else 0, 4); b.le(index, 4); return b.toByteArray()
    }
}

/** One hint at most; a second on the same input makes the KEY refuse the PSBT. */
var PSBT.Input.hint: ByteArray?
    get() = unknown.firstOrNull { it.first.contentEquals(FavillaHint.key) }?.second
    set(v) { unknown.removeAll { it.first.contentEquals(FavillaHint.key) }; if (v != null) unknown.add(FavillaHint.key to v) }

var PSBT.Output.hint: ByteArray?
    get() = unknown.firstOrNull { it.first.contentEquals(FavillaHint.key) }?.second
    set(v) { unknown.removeAll { it.first.contentEquals(FavillaHint.key) }; if (v != null) unknown.add(FavillaHint.key to v) }
