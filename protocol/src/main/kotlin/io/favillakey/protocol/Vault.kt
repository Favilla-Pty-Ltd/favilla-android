// A quantum-safe vault's public lock (6 Dec 2026, firmware issues #115 and #116; the KEY's
// g0/src/pqv.h and harness/pqsb_split/phone.py). The same as the iPhone app's
// BitcoinCore/Sources/FavillaBitcoin/Vault.swift, with the same vector. A TEST: not reviewed yet.
//
// A vault is a P2WSH address locked by hashes of 79 secret numbers instead of a key. The KEY
// shows the lock ("FVPL" v1, UR bytes). The phone rebuilds the script from the commitments and
// takes the lock only if SHA256(script) is the program, so the address is proved, not trusted.
//
//   "FVPL" | ver 1 | level | index u32 LE | program 32 | pub 33 | n (79) | n x commitment 20 | n x coarse 7 (BE)
//
// Two locks (8 Dec 2026, firmware issue #122, the KEY's docs/PQSB_SPLIT.md section 12). V1 is the lock with
// pins: 79 entries, 9 positions. V2 is the lock with tags over groups: the level byte has 0x80 set (0xD0 is
// level 80, 0xD8 level 88), 113 entries, 8 positions, about 20 times fewer tries. The level shown is the byte
// without 0x80.
package io.favillakey.protocol

import java.security.MessageDigest

class VaultLock private constructor(
    /** The level byte as the KEY sends it (0x80 set for V2). */
    val levelByte: Int, val index: Long, val program: ByteArray, val pub: ByteArray,
    val commitments: List<ByteArray>, val coarse: List<ByteArray>,
    /** The witness script, and where each digest's script code starts in it. */
    val script: ByteArray, val codes: List<Int>, val serialized: ByteArray,
) {
    enum class Problem { NOT_A_LOCK, VERSION, LEVEL, COUNT, LENGTH, MISMATCH }
    class Refused(val problem: Problem) : Exception(problem.name)

    /** What is shown: the level without the V2 mark, and the lock as V1 or V2. */
    val level: Int get() = levelByte and 0x7f
    val tagged: Boolean get() = levelByte and TAG_FLAG != 0
    val version: String get() = if (tagged) "V2" else "V1"
    /** How many entries the lock has, and how many positions a spend opens. */
    val n: Int get() = if (tagged) TAG_ENTRIES else ENTRIES
    val h: Int get() = if (tagged) TAG_POSITIONS else POSITIONS

    val scriptPubKey: ByteArray get() = bytesOf(0x00, 0x20) + program
    /** The vault's one address (P2WSH, bc1q..., 62 characters). */
    val address: String get() = Bech32.segwit("bc", 0, program)

    companion object {
        const val ENTRIES = 79
        const val POSITIONS = 9
        const val PINNED = 4
        const val LENGTH = 76 + ENTRIES * 20 + ENTRIES * 7
        /** V2, the lock with tags: its mark in the level byte, and its sizes. */
        const val TAG_FLAG = 0x80
        const val TAG_ENTRIES = 113
        const val TAG_POSITIONS = 8
        const val TAG_GROUPS = 3
        const val TAG_LENGTH = 76 + TAG_ENTRIES * 20 + TAG_ENTRIES * 7
        /** The length each position's opening must have, by level byte: nine positions for V1, eight for V2. */
        val layouts: Map<Int, List<Int>> = buildMap {
            for ((level, first) in listOf(64 to 58, 72 to 57, 80 to 56, 88 to 55)) {
                put(level, listOf(first) + List(8) { 59 })
                put(level or TAG_FLAG, listOf(first) + List(7) { 59 })
            }
        }
        /** The V2 level bytes a KEY makes (level 80 and 88). Taken from a KEY with `keyLevels` (the owner's word, 8 Dec 2026). */
        val keyLevelsV2: Set<Int> = setOf(0xD0, 0xD8)
        /** How many tries a search is expected to take: V1 2^31.79 at level 80, V2 2^27.46; 256 times that at 88. */
        fun expectedTries(level: Int, tagged: Boolean = false): Double = Math.pow(2.0, level - (if (tagged) 52.54 else 48.21))
        /** The levels a KEY makes (firmware 7d098c9): 80 and 88, picked on the KEY. 64 and 72 are test levels. */
        val keyLevels: Set<Int> = setOf(80, 88)

        /** `levels`: the levels taken. From a KEY, 80 or 88; 64 is only the public test vector's. */
        fun read(raw: ByteArray, levels: Set<Int> = keyLevels): VaultLock {
            if (raw.size < 76 || !raw.copyOfRange(0, 4).contentEquals("FVPL".toByteArray())) throw Refused(Problem.NOT_A_LOCK)
            if (raw[4].toInt() != 1) throw Refused(Problem.VERSION)
            val level = raw[5].toInt() and 0xff
            val layout = layouts[level]
            if (level !in levels || layout == null) throw Refused(Problem.LEVEL)
            val tagged = level and TAG_FLAG != 0
            val count = if (tagged) TAG_ENTRIES else ENTRIES
            if ((raw[75].toInt() and 0xff) != count) throw Refused(Problem.COUNT)
            if (raw.size != 76 + 27 * count) throw Refused(Problem.LENGTH)
            var index = 0L
            for (k in 0 until 4) index = index or ((raw[6 + k].toLong() and 0xff) shl (8 * k))
            val program = raw.copyOfRange(10, 42)
            val pub = raw.copyOfRange(42, 75)
            val coms = List(count) { raw.copyOfRange(76 + 20 * it, 96 + 20 * it) }
            val at = 76 + 20 * count
            val coarse = List(count) { raw.copyOfRange(at + 7 * it, at + 7 * it + 7) }
            val (script, codes) = if (tagged) tagScript(coms, pub, layout) else script(coms, pub, layout)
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
            return gatesAndKey(s, pool, pub, layout)
        }

        // V2's schedule (the KEY's phone.py, tag_events): a letter checks a group's tag, 'l' is a lookup of the
        // group on top, 'f' a lookup with a number of its own. Groups A, B, C are joined from 3, 2 and 2 lookups.
        private const val SCHEDULE = "AllBlCllllf"
        private val SIZES = listOf(3, 2, 2)
        private class Event(val kind: Char, val group: Int, val above: Int, val position: Int)
        /** The events, and the positions of each group's copies. */
        private fun tagEvents(): Pair<List<Event>, List<List<Int>>> {
            val stack = ArrayList<Pair<Int, Int>>()
            val events = ArrayList<Event>()
            val copies = SIZES.map { IntArray(it) { -1 } }
            var position = 0
            for (c in SCHEDULE) {
                val g = "ABC".indexOf(c)
                if (g >= 0) {
                    for (j in 0 until SIZES[g]) stack.add(g to j)
                    events.add(Event('T', g, stack.size, -1))
                } else if (c == 'l') {
                    val (tg, tj) = stack.removeAt(stack.size - 1)
                    events.add(Event('l', tg, stack.size, position))
                    copies[tg][tj] = position
                    position += 1
                } else {
                    events.add(Event('f', -1, stack.size, position))
                    position += 1
                }
            }
            return events to copies.map { it.toList() }
        }

        /** The V2 lock script (SegWit PQSB with tags over groups), as the KEY's `tag_script_of` builds it. */
        internal fun tagScript(coms: List<ByteArray>, pub: ByteArray, layout: List<Int>): Pair<ByteArray, List<Int>> {
            val (events, copies) = tagEvents()
            val below = ArrayList<Item>()
            for (g in 0 until TAG_GROUPS) below.add(Item(0, g))
            for (i in TAG_POSITIONS - 1 downTo 0) for (kind in 1..5) below.add(Item(kind, i))
            var pool = TAG_ENTRIES
            var top = 0
            fun depth(it: Item) = top + pool + below.size - 1 - below.indexOf(it)
            val s = java.io.ByteArrayOutputStream()
            fun put(vararg b: Int) { for (x in b) s.write(x) }
            for (j in TAG_ENTRIES downTo 1) { put(20); s.write(coms[j - 1]) }
            for (e in events) {
                if (e.kind == 'T') {
                    for (q in copies[e.group]) { val idx = Item(5, q); s.write(num(depth(idx))); put(0x7a); below.remove(idx); top += 1 }
                    if (SIZES[e.group] == 3) put(0x6f, 0x94, 0x94) else put(0x6e, 0x94, 0x90)
                    top += 1
                    put(0x7a); pool -= 1
                    val tag = Item(0, e.group)
                    s.write(num(depth(tag))); put(0x7a, 0xa6, 0x88); below.remove(tag); top -= 1
                } else {
                    if (e.kind == 'f') { val idx = Item(5, e.position); s.write(num(depth(idx))); put(0x7a); below.remove(idx); top += 1 }
                    put(0x7a); pool -= 1
                    s.write(num(depth(Item(3, e.position)))); put(0x79, 0xa9, 0x88); top -= 1
                }
            }
            check(top == 0)
            return gatesAndKey(s, pool, pub, layout)
        }

        /** The end of both locks' scripts: the pool dropped, the gate of each position, the co-signature key. */
        private fun gatesAndKey(s: java.io.ByteArrayOutputStream, pool: Int, pub: ByteArray, layout: List<Int>): Pair<ByteArray, List<Int>> {
            fun put(vararg b: Int) { for (x in b) s.write(x) }
            repeat(pool / 2) { put(0x6d) }
            repeat(pool % 2) { put(0x75) }
            val codes = arrayListOf(0)
            for (i in layout.indices) {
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

    private fun expand(hrp: String): List<Int> = hrp.map { it.code ushr 5 } + 0 + hrp.map { it.code and 31 }

    private fun convert(data: List<Int>, from: Int, to: Int, pad: Boolean): List<Int>? {
        var acc = 0; var bits = 0; val out = ArrayList<Int>()
        val maxv = (1 shl to) - 1
        for (v in data) {
            if (v ushr from != 0) return null
            acc = (acc shl from) or v; bits += from
            while (bits >= to) { bits -= to; out.add((acc ushr bits) and maxv) }
        }
        if (pad) { if (bits > 0) out.add((acc shl (to - bits)) and maxv) }
        else if (bits >= from || ((acc shl (to - bits)) and maxv) != 0) return null
        return out
    }

    /** A segwit address for any witness version: v0 Bech32, v1+ Bech32m (BIP-350). */
    fun address(hrp: String, version: Int, program: ByteArray): String? {
        if (version !in 0..16) return null
        val five = convert(program.map { it.toInt() and 0xFF }, 8, 5, true) ?: return null
        val data = listOf(version) + five
        val const = if (version == 0) 1 else 0x2bc830a3
        val mod = polymod(expand(hrp) + data + List(6) { 0 }) xor const
        val check = List(6) { (mod ushr (5 * (5 - it))) and 31 }
        return hrp + "1" + (data + check).map { CHARSET[it] }.joinToString("")
    }

    /** (witness version, program) of a segwit address for this prefix, or null. */
    fun decodeAddress(hrp: String, addr: String): Pair<Int, ByteArray>? {
        if (addr != addr.lowercase() && addr != addr.uppercase()) return null
        val a = addr.lowercase()
        if (a.length > 90) return null
        val pos = a.lastIndexOf('1'); if (pos < 0) return null
        val h = a.substring(0, pos); val rest = a.substring(pos + 1)
        if (h != hrp || rest.length < 7) return null
        val data = ArrayList<Int>()
        for (c in rest) { val i = CHARSET.indexOf(c); if (i < 0) return null; data.add(i) }
        val mod = polymod(expand(h) + data)
        val version = data[0]
        if (mod != (if (version == 0) 1 else 0x2bc830a3) || version > 16) return null
        val prog = convert(data.subList(1, data.size - 6), 5, 8, false) ?: return null
        if (prog.size !in 2..40) return null
        if (version == 0 && prog.size != 20 && prog.size != 32) return null
        return version to ByteArray(prog.size) { prog[it].toByte() }
    }
}
