// A quantum-safe vault's public lock (6 Dec 2026, firmware issues #115 and #116; the KEY's
// g0/src/pqv.h and harness/pqsb_split/phone.py). The same as the iPhone app's
// BitcoinCore/Sources/FavillaBitcoin/Vault.swift, with the same vector. A TEST: not reviewed yet.
//
// A vault is a P2WSH address locked by hashes of 79 secret numbers instead of a key. The KEY
// shows the lock ("FVPL" v1, UR bytes). The phone rebuilds the script from the commitments and
// takes the lock only if SHA256(script) is the program, so the address is proved, not trusted.
//
//   "FVPL" | ver 1 | level | index u32 LE | program 32 | pub 33 | n (79) | n x commitment 20 | n x coarse 7 (BE)
package io.favillakey.protocol

import java.security.MessageDigest

class VaultLock private constructor(
    val level: Int, val index: Long, val program: ByteArray, val pub: ByteArray,
    val commitments: List<ByteArray>, val coarse: List<ByteArray>,
    /** The witness script, and where each digest's script code starts in it. */
    val script: ByteArray, val codes: List<Int>, val serialized: ByteArray,
) {
    enum class Problem { NOT_A_LOCK, VERSION, LEVEL, COUNT, LENGTH, MISMATCH }
    class Refused(val problem: Problem) : Exception(problem.name)

    val scriptPubKey: ByteArray get() = bytesOf(0x00, 0x20) + program
    /** The vault's one address (P2WSH, bc1q..., 62 characters). */
    val address: String get() = Bech32.segwit("bc", 0, program)

    companion object {
        const val ENTRIES = 79
        const val POSITIONS = 9
        const val PINNED = 4
        const val LENGTH = 76 + ENTRIES * 20 + ENTRIES * 7
        /** The length each position's opening must have, by level. */
        val layouts: Map<Int, List<Int>> = mapOf(64 to listOf(58) + List(8) { 59 }, 72 to listOf(57) + List(8) { 59 },
            80 to listOf(56) + List(8) { 59 }, 88 to listOf(55) + List(8) { 59 })
        /** The levels a KEY makes (firmware 7d098c9): 80 and 88, picked on the KEY. 64 and 72 are test levels. */
        val keyLevels: Set<Int> = setOf(80, 88)

        /** `levels`: the levels taken. From a KEY, 80 or 88; 64 is only the public test vector's. */
        fun read(raw: ByteArray, levels: Set<Int> = keyLevels): VaultLock {
            if (raw.size < 76 || !raw.copyOfRange(0, 4).contentEquals("FVPL".toByteArray())) throw Refused(Problem.NOT_A_LOCK)
            if (raw[4].toInt() != 1) throw Refused(Problem.VERSION)
            val level = raw[5].toInt() and 0xff
            val layout = layouts[level]
            if (level !in levels || layout == null) throw Refused(Problem.LEVEL)
            if ((raw[75].toInt() and 0xff) != ENTRIES) throw Refused(Problem.COUNT)
            if (raw.size != LENGTH) throw Refused(Problem.LENGTH)
            var index = 0L
            for (k in 0 until 4) index = index or ((raw[6 + k].toLong() and 0xff) shl (8 * k))
            val program = raw.copyOfRange(10, 42)
            val pub = raw.copyOfRange(42, 75)
            val coms = List(ENTRIES) { raw.copyOfRange(76 + 20 * it, 96 + 20 * it) }
            val at = 76 + 20 * ENTRIES
            val coarse = List(ENTRIES) { raw.copyOfRange(at + 7 * it, at + 7 * it + 7) }
            val (script, codes) = script(coms, pub, layout)
            if (!MessageDigest.getInstance("SHA-256").digest(script).contentEquals(program)) throw Refused(Problem.MISMATCH)
            return VaultLock(level, index, program, pub, coms, coarse, script, codes, raw.copyOf())
        }

        /** A number as a script push: OP_0, OP_1 to OP_16, or the smallest little-endian bytes with a sign byte. */
        internal fun num(v: Int): ByteArray {
            if (v == 0) return bytesOf(0x00)
            if (v <= 16) return bytesOf(0x50 + v)
            val e = ArrayList<Byte>()
            var x = v
            while (x > 0) { e.add((x and 0xff).toByte()); x = x shr 8 }
            if (e.last().toInt() and 0x80 != 0) e.add(0)
            return bytesOf(e.size) + e.toByteArray()
        }

        private data class Item(val kind: Int, val i: Int)     // kind: 0 tag, 1 T, 2 A, 3 H, 4 B, 5 idx

        /** The lock script (SegWit PQSB with pins), as the KEY's `script_of` builds it. */
        internal fun script(coms: List<ByteArray>, pub: ByteArray, layout: List<Int>): Pair<ByteArray, List<Int>> {
            val below = ArrayList<Item>()
            for (i in POSITIONS - 1 downTo 0) {
                if (i < PINNED) below.add(Item(0, i))
                for (kind in 1..5) below.add(Item(kind, i))
            }
            var pool = ENTRIES
            var top = 0
            fun depth(it: Item) = top + pool + below.size - 1 - below.indexOf(it)
            val s = java.io.ByteArrayOutputStream()
            fun put(vararg b: Int) { for (x in b) s.write(x) }
            for (j in ENTRIES downTo 1) { put(20); s.write(coms[j - 1]) }
            for (i in 0 until POSITIONS) {
                val idx = Item(5, i)
                if (i < PINNED) { s.write(num(depth(idx))); put(0x79) }
                else { s.write(num(depth(idx))); put(0x7a); below.remove(idx) }
                put(0x7a); pool -= 1; top = 1
                s.write(num(depth(Item(3, i)))); put(0x79, 0xa9, 0x88); top = 0
                if (i < PINNED) {
                    s.write(num(depth(idx))); put(0x7a); below.remove(idx)
                    if (i > 0) { s.write(num(i)); put(0x93) }
                    put(0x7a); pool -= 1; top = 1
                    val tag = Item(0, i)
                    s.write(num(depth(tag))); put(0x7a, 0xa6, 0x88); below.remove(tag); top = 0
                }
            }
            repeat(pool / 2) { put(0x6d) }
            repeat(pool % 2) { put(0x75) }
            val codes = arrayListOf(0)
            for (i in 0 until POSITIONS) {
                put(0x78); s.write(num(3)); put(0x79, 0xad); s.write(num(3)); put(0x79, 0x82); s.write(num(layout[i])); put(0x88, 0x78, 0xad, 0xab)
                codes.add(s.size())
                put(0xad, 0xad)
            }
            put(33); s.write(pub); put(0xac)
            return s.toByteArray() to codes
        }
    }
}

/** Bech32 (BIP-173) for a version 0 witness program: what a vault's address is written in. */
object Bech32 {
    private const val CHARSET = "qpzry9x8gf2tvdw0s3jn54khce6mua7l"
    private fun polymod(v: List<Int>): Int {
        val gen = intArrayOf(0x3b6a57b2, 0x26508e6d, 0x1ea119fa, 0x3d4233dd, 0x2a1462b3)
        var chk = 1
        for (x in v) {
            val b = chk ushr 25
            chk = ((chk and 0x1ffffff) shl 5) xor x
            for (i in 0 until 5) if ((b ushr i) and 1 == 1) chk = chk xor gen[i]
        }
        return chk
    }
    fun segwit(hrp: String, version: Int, program: ByteArray): String {
        val data = ArrayList<Int>().apply { add(version) }
        var acc = 0; var bits = 0
        for (b in program) {
            acc = (acc shl 8) or (b.toInt() and 0xff); bits += 8
            while (bits >= 5) { bits -= 5; data.add((acc ushr bits) and 31) }
        }
        if (bits > 0) data.add((acc shl (5 - bits)) and 31)
        val expanded = hrp.map { it.code ushr 5 } + 0 + hrp.map { it.code and 31 }
        val mod = polymod(expanded + data + List(6) { 0 }) xor 1
        val check = List(6) { (mod ushr (5 * (5 - it))) and 31 }
        return hrp + "1" + (data + check).map { CHARSET[it] }.joinToString("")
    }
}
