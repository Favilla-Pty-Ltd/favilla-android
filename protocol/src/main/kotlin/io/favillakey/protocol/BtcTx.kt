// BtcTx.kt - a Bitcoin transaction: reading one (from a server or a PSBT),
// writing one (to sign and to broadcast), its id and its size. The Kotlin twin
// of BitcoinCore's Transaction.swift, byte-for-byte, tested on Linux. Pure: no
// secp256k1. Values are sats in a Long (well within 2^63); 32-bit fields are
// carried as Long too and masked on the wire.
package io.favillakey.protocol

internal class ByteReader(val b: ByteArray) {
    var pos = 0
    val atEnd: Boolean get() = pos >= b.size
    fun take(n: Int): ByteArray? {
        if (n < 0 || pos + n > b.size) return null
        val out = b.copyOfRange(pos, pos + n); pos += n; return out
    }
    fun u8(): Int? = take(1)?.let { it[0].toInt() and 0xFF }
    fun le(n: Int): Long? {
        val d = take(n) ?: return null
        var v = 0L; for (i in d.indices.reversed()) v = (v shl 8) or (d[i].toLong() and 0xFF)
        return v
    }
    fun varint(): Long? {
        val f = u8() ?: return null
        return when (f) { 0xFD -> le(2); 0xFE -> le(4); 0xFF -> le(8); else -> f.toLong() }
    }
    fun varbytes(): ByteArray? {
        val n = varint() ?: return null
        if (n < 0 || n > (b.size - pos).toLong()) return null
        return take(n.toInt())
    }
}

internal class Buf {
    private val out = ArrayList<Byte>(256)
    fun bytes(d: ByteArray) { for (x in d) out.add(x) }
    fun le(v: Long, n: Int) { for (i in 0 until n) out.add(((v ushr (8 * i)) and 0xFF).toByte()) }
    fun varint(v: Long) {
        when { v < 0xFD -> out.add(v.toByte()); v <= 0xFFFF -> { out.add(0xFD.toByte()); le(v, 2) }
            v <= 0xFFFFFFFFL -> { out.add(0xFE.toByte()); le(v, 4) }; else -> { out.add(0xFF.toByte()); le(v, 8) } }
    }
    fun varbytes(d: ByteArray) { varint(d.size.toLong()); bytes(d) }
    fun toByteArray(): ByteArray = out.toByteArray()
}

data class TxIn(
    val prevTxid: ByteArray,          // as on the wire (the reverse of the hex people read)
    val vout: Long,
    var scriptSig: ByteArray = ByteArray(0),
    var sequence: Long = 0xFFFFFFFDL, // signals replace-by-fee, as Sparrow does
    var witness: MutableList<ByteArray> = ArrayList(),
) {
    val prevTxidHex: String get() = prevTxid.reversedArray().hex()
}

data class TxOut(val value: Long, val script: ByteArray) {
    fun serialized(): ByteArray { val b = Buf(); b.le(value, 8); b.varbytes(script); return b.toByteArray() }
}

class BitcoinTx {
    var version: Long = 2
    val inputs = ArrayList<TxIn>()
    val outputs = ArrayList<TxOut>()
    var locktime: Long = 0

    val hasWitness: Boolean get() = inputs.any { it.witness.isNotEmpty() }

    fun serialized(witness: Boolean = true): ByteArray {
        val w = witness && hasWitness
        val d = Buf()
        d.le(version, 4)
        if (w) d.bytes(byteArrayOf(0x00, 0x01))
        d.varint(inputs.size.toLong())
        for (i in inputs) { d.bytes(i.prevTxid); d.le(i.vout, 4); d.varbytes(i.scriptSig); d.le(i.sequence, 4) }
        d.varint(outputs.size.toLong())
        for (o in outputs) d.bytes(o.serialized())
        if (w) for (i in inputs) { d.varint(i.witness.size.toLong()); for (item in i.witness) d.varbytes(item) }
        d.le(locktime, 4)
        return d.toByteArray()
    }

    /** The id as people read it (hex, reversed). */
    val txid: String get() = BtcHash.sha256d(serialized(false)).reversedArray().hex()
    /** The id as it sits in another transaction's input. */
    val txidWire: ByteArray get() = BtcHash.sha256d(serialized(false))

    val weight: Int get() = serialized(false).size * 3 + serialized(true).size
    val vsize: Int get() = (weight + 3) / 4

    /** The hash a segwit v0 input's signature covers (BIP-143), SIGHASH_ALL. */
    fun sighashV0(k: Int, scriptCode: ByteArray, value: Long): ByteArray {
        val prevouts = Buf(); val seqs = Buf(); val outs = Buf()
        for (i in inputs) { prevouts.bytes(i.prevTxid); prevouts.le(i.vout, 4); seqs.le(i.sequence, 4) }
        for (o in outputs) outs.bytes(o.serialized())
        val d = Buf()
        d.le(version, 4)
        d.bytes(BtcHash.sha256d(prevouts.toByteArray())); d.bytes(BtcHash.sha256d(seqs.toByteArray()))
        d.bytes(inputs[k].prevTxid); d.le(inputs[k].vout, 4)
        d.varbytes(scriptCode)
        d.le(value, 8); d.le(inputs[k].sequence, 4)
        d.bytes(BtcHash.sha256d(outs.toByteArray()))
        d.le(locktime, 4); d.le(1, 4)
        return BtcHash.sha256d(d.toByteArray())
    }

    companion object {
        fun parse(raw: ByteArray): BitcoinTx? {
            val r = ByteReader(raw)
            val tx = BitcoinTx()
            tx.version = r.le(4) ?: return null
            var segwit = false
            if (r.pos + 2 <= raw.size && raw[r.pos].toInt() == 0x00 && raw[r.pos + 1].toInt() == 0x01) { segwit = true; r.pos += 2 }
            val nin = r.varint() ?: return null
            if (nin < 0 || nin > 100_000) return null
            for (n in 0 until nin) {
                val id = r.take(32) ?: return null; val vo = r.le(4) ?: return null
                val ss = r.varbytes() ?: return null; val sq = r.le(4) ?: return null
                tx.inputs.add(TxIn(id, vo, ss, sq))
            }
            val nout = r.varint() ?: return null
            if (nout < 0 || nout > 100_000) return null
            for (n in 0 until nout) {
                val value = r.le(8) ?: return null; val sc = r.varbytes() ?: return null
                tx.outputs.add(TxOut(value, sc))
            }
            if (segwit) for (k in tx.inputs.indices) {
                val n = r.varint() ?: return null
                if (n < 0 || n > 10_000) return null
                for (j in 0 until n) tx.inputs[k].witness.add(r.varbytes() ?: return null)
            }
            tx.locktime = r.le(4) ?: return null
            if (!r.atEnd) return null
            return tx
        }
    }
}
