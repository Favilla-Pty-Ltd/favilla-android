// BtcPSBT.kt - a Partially Signed Bitcoin Transaction (BIP-174, version 0):
// what the wallet hands the KEY to sign and what comes back. The wallet makes
// it, merges what each signer returns, checks every signature (BtcEC), and
// finishes it into a transaction to broadcast. The Kotlin twin of BitcoinCore's
// PSBT.swift. Pure, tested on Linux.
package io.favillakey.protocol

class PSBT private constructor() {
    class Derivation(val pub: ByteArray, val fingerprint: ByteArray, val path: List<Long>)

    class Input {
        var witnessUtxo: TxOut? = null
        var previousTx: ByteArray? = null
        var witnessScript: ByteArray? = null
        val derivations = ArrayList<Derivation>()
        val partialSigs = ArrayList<Pair<ByteArray, ByteArray>>()   // (pub, sig = DER + sighash byte)
        var finalWitness: List<ByteArray>? = null
        val unknown = ArrayList<Pair<ByteArray, ByteArray>>()

        fun serialized(): ByteArray {
            val d = Buf()
            previousTx?.let { d.bytes(pairOf(byteArrayOf(0x00), it)) }
            witnessUtxo?.let { d.bytes(pairOf(byteArrayOf(0x01), it.serialized())) }
            for (s in partialSigs.sortedWith { a, b -> lex(a.first, b.first) }) d.bytes(pairOf(byteArrayOf(0x02) + s.first, s.second))
            witnessScript?.let { d.bytes(pairOf(byteArrayOf(0x05), it)) }
            for (x in derivations.sortedWith { a, b -> lex(a.pub, b.pub) }) d.bytes(pairOf(byteArrayOf(0x06) + x.pub, derivationValue(x)))
            finalWitness?.let { d.bytes(pairOf(byteArrayOf(0x08), witnessStack(it))) }
            for ((k, v) in unknown) d.bytes(pairOf(k, v))
            d.bytes(byteArrayOf(0x00))
            return d.toByteArray()
        }
    }

    class Output {
        var witnessScript: ByteArray? = null
        val derivations = ArrayList<Derivation>()
        val unknown = ArrayList<Pair<ByteArray, ByteArray>>()
        fun serialized(): ByteArray {
            val d = Buf()
            witnessScript?.let { d.bytes(pairOf(byteArrayOf(0x01), it)) }
            for (x in derivations.sortedWith { a, b -> lex(a.pub, b.pub) }) d.bytes(pairOf(byteArrayOf(0x02) + x.pub, derivationValue(x)))
            for ((k, v) in unknown) d.bytes(pairOf(k, v))
            d.bytes(byteArrayOf(0x00))
            return d.toByteArray()
        }
    }

    lateinit var tx: BitcoinTx            // unsigned: no scriptSigs, no witnesses
    lateinit var inputs: ArrayList<Input>
    lateinit var outputs: ArrayList<Output>
    val globalUnknown = ArrayList<Pair<ByteArray, ByteArray>>()

    sealed class MergeProblem : Exception() {
        object DifferentTransaction : MergeProblem()
        class BadSignature(val input: Int) : MergeProblem()
    }

    fun serialized(): ByteArray {
        val d = Buf()
        d.bytes(byteArrayOf(0x70, 0x73, 0x62, 0x74, 0xFF.toByte()))
        d.bytes(pairOf(byteArrayOf(0x00), tx.serialized(false)))
        for ((k, v) in globalUnknown) d.bytes(pairOf(k, v))
        d.bytes(byteArrayOf(0x00))
        for (i in inputs) d.bytes(i.serialized())
        for (o in outputs) d.bytes(o.serialized())
        return d.toByteArray()
    }
    fun base64(): String = java.util.Base64.getEncoder().encodeToString(serialized())

    /** What input k spends, proven from the previous transaction when it is there. */
    fun spent(k: Int): TxOut? {
        inputs[k].previousTx?.let { raw ->
            val prev = BitcoinTx.parse(raw)
            if (prev != null && prev.txidWire.contentEquals(tx.inputs[k].prevTxid) && tx.inputs[k].vout < prev.outputs.size)
                return prev.outputs[tx.inputs[k].vout.toInt()]
        }
        return inputs[k].witnessUtxo
    }

    private fun scriptCode(k: Int): Pair<ByteArray, Boolean>? {
        val spk = spent(k)?.script ?: return null
        if (spk.size == 22 && spk[0].toInt() == 0 && spk[1].toInt() == 20)
            return (byteArrayOf(0x76, 0xA9.toByte(), 0x14) + spk.copyOfRange(2, spk.size) + byteArrayOf(0x88.toByte(), 0xAC.toByte())) to false
        if (spk.size == 34 && spk[0].toInt() == 0 && spk[1].toInt() == 32) {
            val ws = inputs[k].witnessScript ?: return null
            if (BtcHash.sha256(ws).contentEquals(spk.copyOfRange(2, spk.size))) return ws to true
        }
        return null
    }

    /** True when sig (DER + the SIGHASH_ALL byte) is this key's signature for input k. */
    fun verifies(k: Int, pub: ByteArray, sig: ByteArray): Boolean {
        val sc = scriptCode(k) ?: return false
        val value = spent(k)?.value ?: return false
        if (sig.isEmpty() || sig.last().toInt() != 0x01) return false
        val rs = Secp256k1.parseDER(sig.copyOfRange(0, sig.size - 1)) ?: return false
        return Secp256k1.verify(pub, tx.sighashV0(k, sc.first, value), rs.first, rs.second)
    }

    fun signatureCount(k: Int): Pair<Int, Int> {
        val sc = scriptCode(k) ?: return 0 to 1
        if (sc.second) { val ms = multisigKeys(sc.first) ?: return 0 to 1; return inputs[k].partialSigs.count { s -> ms.second.any { it.contentEquals(s.first) } } to ms.first }
        return (if (inputs[k].partialSigs.isEmpty()) 0 else 1) to 1
    }

    val isFullySigned: Boolean get() = inputs.indices.all { val c = signatureCount(it); c.first >= c.second }

    /** Take the signatures a signer returned: same transaction to the byte, every
     *  signature must verify, or nothing is taken. Returns how many are new. */
    fun merge(signed: PSBT): Int {
        if (!signed.tx.serialized(false).contentEquals(tx.serialized(false)) || signed.inputs.size != inputs.size) throw MergeProblem.DifferentTransaction
        val add = ArrayList<Triple<Int, ByteArray, ByteArray>>()
        for (k in inputs.indices) {
            val sigs = ArrayList(signed.inputs[k].partialSigs)
            val w = signed.inputs[k].finalWitness
            if (w != null && w.size == 2 && w[1].size == 33) sigs.add(w[1] to w[0])
            if (w != null && w.size >= 3) {
                val ws = inputs[k].witnessScript
                if (ws != null && w.last().contentEquals(ws)) {
                    val ms = multisigKeys(ws)
                    if (ms != null) for (s in w.subList(1, w.size - 1)) { val key = ms.second.firstOrNull { verifies(k, it, s) }; if (key != null) sigs.add(key to s) }
                }
            }
            for (s in sigs) {
                if (inputs[k].partialSigs.any { it.first.contentEquals(s.first) }) continue
                val spk = spent(k)?.script
                if (spk != null && spk.size == 22 && spk[0].toInt() == 0 && !BtcHash.hash160(s.first).contentEquals(spk.copyOfRange(2, spk.size))) throw MergeProblem.BadSignature(k)
                if (!verifies(k, s.first, s.second)) throw MergeProblem.BadSignature(k)
                add.add(Triple(k, s.first, s.second))
            }
        }
        for ((k, pub, sig) in add) if (inputs[k].partialSigs.none { it.first.contentEquals(pub) }) inputs[k].partialSigs.add(pub to sig)
        return add.size
    }

    /** The finished transaction, ready to broadcast; null until every input is signed. */
    fun finalized(): BitcoinTx? {
        val t = tx
        for (k in inputs.indices) {
            val sc = scriptCode(k) ?: return null
            if (sc.second) {
                val ms = multisigKeys(sc.first) ?: return null
                val sigs = ms.second.mapNotNull { key -> inputs[k].partialSigs.firstOrNull { it.first.contentEquals(key) }?.second }
                if (sigs.size < ms.first) return null
                t.inputs[k].witness = (listOf(ByteArray(0)) + sigs.take(ms.first) + listOf(sc.first)).toMutableList()
            } else {
                val s = inputs[k].partialSigs.firstOrNull() ?: return null
                if (!BtcHash.hash160(s.first).contentEquals(sc.first.copyOfRange(3, 23))) return null
                t.inputs[k].witness = mutableListOf(s.second, s.first)
            }
        }
        return t
    }

    companion object {
        const val LIMIT_INPUTS = 8
        const val LIMIT_OUTPUTS = 8

        fun create(src: BitcoinTx): PSBT {
            val p = PSBT()
            val t = BitcoinTx(); t.version = src.version; t.locktime = src.locktime
            for (i in src.inputs) t.inputs.add(TxIn(i.prevTxid, i.vout, ByteArray(0), i.sequence))
            for (o in src.outputs) t.outputs.add(TxOut(o.value, o.script))
            p.tx = t
            p.inputs = ArrayList((0 until t.inputs.size).map { Input() })
            p.outputs = ArrayList((0 until t.outputs.size).map { Output() })
            return p
        }

        private fun pairOf(key: ByteArray, value: ByteArray): ByteArray {
            val d = Buf(); d.varbytes(key); d.varbytes(value); return d.toByteArray()
        }
        private fun derivationValue(x: Derivation): ByteArray {
            val d = Buf(); d.bytes(x.fingerprint); for (p in x.path) d.le(p, 4); return d.toByteArray()
        }
        private fun witnessStack(w: List<ByteArray>): ByteArray {
            val d = Buf(); d.varint(w.size.toLong()); for (i in w) d.varbytes(i); return d.toByteArray()
        }
        private fun lex(a: ByteArray, b: ByteArray): Int {
            val n = minOf(a.size, b.size)
            for (i in 0 until n) { val x = (a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF); if (x != 0) return x }
            return a.size - b.size
        }

        private fun map(r: ByteReader): List<Pair<ByteArray, ByteArray>>? {
            val out = ArrayList<Pair<ByteArray, ByteArray>>()
            while (true) {
                val klen = r.varint() ?: return null
                if (klen == 0L) return out
                if (klen > (r.b.size - r.pos).toLong()) return null
                val k = r.take(klen.toInt()) ?: return null
                val v = r.varbytes() ?: return null
                out.add(k to v)
            }
        }

        private fun derivation(key: ByteArray, value: ByteArray): Derivation? {
            if (key.size != 34 || value.size < 4 || value.size % 4 != 0) return null
            val r = ByteReader(value.copyOfRange(4, value.size))
            val path = ArrayList<Long>()
            while (!r.atEnd) path.add(r.le(4) ?: return null)
            return Derivation(key.copyOfRange(1, key.size), value.copyOfRange(0, 4), path)
        }

        /** The public keys of a multisig witness script, in order, and how many must sign. */
        fun multisigKeys(ws: ByteArray): Pair<Int, List<ByteArray>>? {
            if (ws.size < 37 || (ws.last().toInt() and 0xFF) != 0xAE || (ws[0].toInt() and 0xFF) !in 0x51..0x60) return null
            val keys = ArrayList<ByteArray>(); var p = 1
            while (p < ws.size - 2) {
                if ((ws[p].toInt() and 0xFF) != 33 || p + 34 > ws.size - 2) return null
                keys.add(ws.copyOfRange(p + 1, p + 34)); p += 34
            }
            val n = (ws[ws.size - 2].toInt() and 0xFF) - 0x50; val m = (ws[0].toInt() and 0xFF) - 0x50
            return if (n == keys.size && m in 1..n) m to keys else null
        }

        fun parse(raw: ByteArray): PSBT? {
            val r = ByteReader(raw)
            val magic = r.take(5) ?: return null
            if (!magic.contentEquals(byteArrayOf(0x70, 0x73, 0x62, 0x74, 0xFF.toByte()))) return null
            val g = map(r) ?: return null
            var t: BitcoinTx? = null
            val gu = ArrayList<Pair<ByteArray, ByteArray>>()
            for ((k, v) in g) if (k.size == 1 && k[0].toInt() == 0x00) t = BitcoinTx.parse(v) else gu.add(k to v)
            val utx = t ?: return null
            if (utx.inputs.isEmpty() || !utx.inputs.all { it.scriptSig.isEmpty() }) return null
            val p = PSBT(); p.tx = utx; p.globalUnknown.addAll(gu)
            p.inputs = ArrayList(); p.outputs = ArrayList()
            for (ui in utx.inputs) {
                val m = map(r) ?: return null
                val i = Input()
                for ((k, v) in m) when {
                    k.size == 1 && k[0].toInt() == 0x00 -> i.previousTx = v
                    k.size == 1 && k[0].toInt() == 0x01 -> {
                        val vr = ByteReader(v); val value = vr.le(8) ?: return null; val sc = vr.varbytes() ?: return null
                        if (!vr.atEnd) return null; i.witnessUtxo = TxOut(value, sc)
                    }
                    k.size == 34 && k[0].toInt() == 0x02 -> i.partialSigs.add(k.copyOfRange(1, k.size) to v)
                    k.size == 1 && k[0].toInt() == 0x05 -> i.witnessScript = v
                    k[0].toInt() == 0x06 -> i.derivations.add(derivation(k, v) ?: return null)
                    k.size == 1 && k[0].toInt() == 0x08 -> {
                        val vr = ByteReader(v); val n = vr.varint() ?: return null
                        if (n > 1000) return null
                        val w = ArrayList<ByteArray>(); for (x in 0 until n) w.add(vr.varbytes() ?: return null)
                        i.finalWitness = w
                    }
                    else -> i.unknown.add(k to v)
                }
                p.inputs.add(i)
            }
            for (uo in utx.outputs) {
                val m = map(r) ?: return null
                val o = Output()
                for ((k, v) in m) when {
                    k.size == 1 && k[0].toInt() == 0x01 -> o.witnessScript = v
                    k[0].toInt() == 0x02 -> o.derivations.add(derivation(k, v) ?: return null)
                    else -> o.unknown.add(k to v)
                }
                p.outputs.add(o)
            }
            return if (r.atEnd) p else null
        }

        fun fromBase64(s: String): PSBT? = try { parse(java.util.Base64.getDecoder().decode(s.trim())) } catch (e: Exception) { null }
    }
}
