// BtcUR.kt - Uniform Resources (BCR-2020-005): how a PSBT or a wallet crosses
// between the phone's screen and camera and the KEY's, as one QR code or an
// animated run of them. Bytewords (minimal), CRC-32, the small CBOR UR uses,
// and the fountain code for missed frames. The Kotlin twin of BitcoinCore's
// UR.swift, checked against the same bc-ur vectors. Pure, no secp256k1.
package io.favillakey.protocol

object Crc32 {
    private val table: UIntArray = UIntArray(256) { i ->
        var c = i.toUInt()
        repeat(8) { c = if ((c and 1u) != 0u) 0xEDB88320u xor (c shr 1) else c shr 1 }
        c
    }
    fun checksum(d: ByteArray): UInt {
        var c = 0xFFFFFFFFu
        for (b in d) c = table[((c xor (b.toUInt() and 0xFFu)) and 0xFFu).toInt()] xor (c shr 8)
        return c xor 0xFFFFFFFFu
    }
    fun be32(v: UInt): ByteArray = byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())
    fun bytes(d: ByteArray): ByteArray = be32(checksum(d))
}

object Bytewords {
    private const val WORDS = "ableacidalsoapexaquaarchatomauntawayaxisbackbaldbarnbeltbetabiasbluebodybragbrewbulbbuzzcalmcashcatschefcityclawcodecolacookcostcruxcurlcuspcyandarkdatadaysdelidicedietdoordowndrawdropdrumdulldutyeacheasyechoedgeepicevenexamexiteyesfactfairfernfigsfilmfishfizzflapflewfluxfoxyfreefrogfuelfundgalagamegeargemsgiftgirlglowgoodgraygrimgurugushgyrohalfhanghardhawkheathelphighhillholyhopehornhutsicedideaidleinchinkyintoirisironitemjadejazzjoinjoltjowljudojugsjumpjunkjurykeepkenokeptkeyskickkilnkingkitekiwiknoblamblavalazyleaflegsliarlimplionlistlogoloudloveluaulucklungmainmanymathmazememomenumeowmildmintmissmonknailnavyneednewsnextnoonnotenumbobeyoboeomitonyxopenovalowlspaidpartpeckplaypluspoempoolposepuffpumapurrquadquizraceramprealredorichroadrockroofrubyruinrunsrustsafesagascarsetssilkskewslotsoapsolosongstubsurfswantacotasktaxitenttiedtimetinytoiltombtoystriptunatwinuglyundouniturgeuservastveryvetovialvibeviewvisavoidvowswallwandwarmwaspwavewaxywebswhatwhenwhizwolfworkyankyawnyellyogayurtzapszerozestzinczonezoom"
    private val words = WORDS.toByteArray(Charsets.US_ASCII)
    private val lookup: HashMap<Int, Int> = HashMap<Int, Int>().apply {
        for (i in 0 until 256) put(((words[i * 4].toInt() and 0xFF) shl 8) or (words[i * 4 + 3].toInt() and 0xFF), i)
    }

    fun encode(d: ByteArray): String {
        val body = d + Crc32.bytes(d)
        val out = ByteArray(body.size * 2)
        for ((k, b) in body.withIndex()) { val i = b.toInt() and 0xFF; out[k * 2] = words[i * 4]; out[k * 2 + 1] = words[i * 4 + 3] }
        return String(out, Charsets.US_ASCII)
    }

    fun decode(s: String): ByteArray? {
        val c = s.lowercase().toByteArray(Charsets.US_ASCII)
        if (c.size % 2 != 0 || c.size < 8) return null
        val out = ByteArray(c.size / 2)
        var i = 0
        while (i < c.size) {
            val b = lookup[((c[i].toInt() and 0xFF) shl 8) or (c[i + 1].toInt() and 0xFF)] ?: return null
            out[i / 2] = b.toByte(); i += 2
        }
        val body = out.copyOfRange(0, out.size - 4)
        return if (Crc32.bytes(body).contentEquals(out.copyOfRange(out.size - 4, out.size))) body else null
    }
}

/** The small part of CBOR that UR and its registry types use (with tags). */
sealed class URCBOR {
    data class Uint(val v: ULong) : URCBOR()
    data class Bytes(val d: ByteArray) : URCBOR()
    data class Text(val s: String) : URCBOR()
    data class Arr(val a: List<URCBOR>) : URCBOR()
    data class Map_(val m: List<Pair<URCBOR, URCBOR>>) : URCBOR()
    data class Tagged(val t: ULong, val v: URCBOR) : URCBOR()
    data class Bool_(val b: Boolean) : URCBOR()
    object Null : URCBOR()

    fun encoded(): ByteArray = when (this) {
        is Uint -> head(0, v)
        is Bytes -> head(2, d.size.toULong()) + d
        is Text -> { val u = s.toByteArray(); head(3, u.size.toULong()) + u }
        is Arr -> a.fold(head(4, a.size.toULong())) { acc, x -> acc + x.encoded() }
        is Map_ -> m.fold(head(5, m.size.toULong())) { acc, kv -> acc + kv.first.encoded() + kv.second.encoded() }
        is Tagged -> head(6, t) + v.encoded()
        is Bool_ -> byteArrayOf(if (b) 0xF5.toByte() else 0xF4.toByte())
        is Null -> byteArrayOf(0xF6.toByte())
    }

    operator fun get(key: ULong): URCBOR? {
        if (this !is Map_) return null
        for ((k, v) in m) if (k is Uint && k.v == key) return v
        return null
    }
    val data: ByteArray? get() = (this as? Bytes)?.d
    val uintValue: ULong? get() = (this as? Uint)?.v
    val list: List<URCBOR>? get() = (this as? Arr)?.a
    val untagged: URCBOR get() = (this as? Tagged)?.v ?: this
    val tag: ULong? get() = (this as? Tagged)?.t

    companion object {
        fun head(major: Int, n: ULong): ByteArray {
            val m = (major shl 5)
            return when {
                n < 24u -> byteArrayOf((m or n.toInt()).toByte())
                n <= 0xFFu -> byteArrayOf((m or 24).toByte(), n.toByte())
                n <= 0xFFFFu -> byteArrayOf((m or 25).toByte(), (n shr 8).toByte(), n.toByte())
                n <= 0xFFFFFFFFu -> byteArrayOf((m or 26).toByte()) + ByteArray(4) { (n shr (24 - 8 * it)).toByte() }
                else -> byteArrayOf((m or 27).toByte()) + ByteArray(8) { (n shr (56 - 8 * it)).toByte() }
            }
        }

        fun decode(d: ByteArray): URCBOR? {
            val pos = intArrayOf(0)
            val v = item(d, pos, 0) ?: return null
            return if (pos[0] == d.size) v else null
        }

        private fun item(b: ByteArray, pos: IntArray, depth: Int): URCBOR? {
            if (depth >= 24 || pos[0] >= b.size) return null
            val ib = b[pos[0]].toInt() and 0xFF; pos[0]++
            val major = ib shr 5; val info = ib and 0x1F
            var n = 0uL
            when (info) {
                in 0..23 -> n = info.toULong()
                24, 25, 26, 27 -> {
                    val k = if (info == 24) 1 else if (info == 25) 2 else if (info == 26) 4 else 8
                    if (pos[0] + k > b.size) return null
                    for (i in 0 until k) n = (n shl 8) or (b[pos[0] + i].toULong() and 0xFFuL)
                    pos[0] += k
                }
                else -> if (major != 7) return null
            }
            return when (major) {
                0 -> Uint(n)
                2, 3 -> {
                    if (n > (b.size - pos[0]).toULong()) return null
                    val s = b.copyOfRange(pos[0], pos[0] + n.toInt()); pos[0] += n.toInt()
                    if (major == 2) Bytes(s) else Text(String(s, Charsets.UTF_8))
                }
                4 -> {
                    if (n > b.size.toULong()) return null
                    val a = ArrayList<URCBOR>()
                    for (i in 0 until n.toInt()) a.add(item(b, pos, depth + 1) ?: return null)
                    Arr(a)
                }
                5 -> {
                    if (n > b.size.toULong()) return null
                    val m = ArrayList<Pair<URCBOR, URCBOR>>()
                    for (i in 0 until n.toInt()) { val k = item(b, pos, depth + 1) ?: return null; val v = item(b, pos, depth + 1) ?: return null; m.add(k to v) }
                    Map_(m)
                }
                6 -> Tagged(n, item(b, pos, depth + 1) ?: return null)
                7 -> if (info == 20) Bool_(false) else if (info == 21) Bool_(true) else if (info == 22) Null else null
                else -> null
            }
        }
    }
}

/** xoshiro256**, seeded with SHA-256, for the fountain code. */
private class Xoshiro(seed: ByteArray) {
    val s: ULongArray
    init {
        val d = BtcHash.sha256(seed)
        s = ULongArray(4) { i -> (0 until 8).fold(0uL) { acc, j -> (acc shl 8) or (d[i * 8 + j].toULong() and 0xFFuL) } }
    }
    private fun rotl(x: ULong, k: Int): ULong = (x shl k) or (x shr (64 - k))
    fun next(): ULong {
        val result = rotl(s[1] * 5uL, 7) * 9uL
        val t = s[1] shl 17
        s[2] = s[2] xor s[0]; s[3] = s[3] xor s[1]; s[1] = s[1] xor s[2]; s[0] = s[0] xor s[3]
        s[2] = s[2] xor t
        s[3] = rotl(s[3], 45)
        return result
    }
    fun nextDouble(): Double = next().toDouble() / 18446744073709551616.0
    fun nextInt(low: Int, high: Int): Int = Math.floor(nextDouble() * (high - low + 1)).toInt() + low
}

object Fountain {
    fun chooseFragments(seqNum: Long, seqLen: Int, checksum: UInt): List<Int> {
        if (seqNum <= seqLen) return listOf((seqNum - 1).toInt())
        val rng = Xoshiro(Crc32.be32(seqNum.toUInt()) + Crc32.be32(checksum))
        val n = seqLen
        val p = DoubleArray(n) { 1.0 / (it + 1) }
        val sum = p.sum()
        for (i in 0 until n) p[i] = p[i] * n / sum
        val prob = DoubleArray(n); val alias = IntArray(n)
        val small = ArrayList<Int>(); val large = ArrayList<Int>()
        for (i in n - 1 downTo 0) if (p[i] < 1) small.add(i) else large.add(i)
        while (small.isNotEmpty() && large.isNotEmpty()) {
            val less = small.removeAt(small.size - 1); val more = large.removeAt(large.size - 1)
            prob[less] = p[less]; alias[less] = more
            p[more] = (p[more] + p[less]) - 1
            if (p[more] < 1) small.add(more) else large.add(more)
        }
        while (large.isNotEmpty()) prob[large.removeAt(large.size - 1)] = 1.0
        while (small.isNotEmpty()) prob[small.removeAt(small.size - 1)] = 1.0
        val c = Math.floor(rng.nextDouble() * n).toInt()
        val degree = (if (rng.nextDouble() < prob[c]) c else alias[c]) + 1
        val remaining = ArrayList((0 until n).toList()); val shuffled = ArrayList<Int>()
        while (remaining.isNotEmpty()) shuffled.add(remaining.removeAt(rng.nextInt(0, remaining.size - 1)))
        return shuffled.take(degree)
    }
    fun xor(a: ByteArray, b: ByteArray): ByteArray = ByteArray(minOf(a.size, b.size)) { (a[it].toInt() xor b[it].toInt()).toByte() }
}

/** Turns one message into as many UR parts as asked: "ur:type/seq-len/..." to show as QR codes. */
class UREncoder(val type: String, private val message: ByteArray, maxFragment: Int = 160) {
    private val fragments: List<ByteArray>
    private val checksum = Crc32.checksum(message)
    var seqNum: Long = 0; private set
    val seqLen: Int get() = fragments.size
    val isSinglePart: Boolean get() = fragments.size == 1

    init {
        val count = maxOf(1, (message.size + maxFragment - 1) / maxFragment)
        val len = maxOf(1, (message.size + count - 1) / count)
        fragments = (0 until count).map { i ->
            val start = i * len
            val slice = message.copyOfRange(minOf(start, message.size), minOf(start + len, message.size))
            if (slice.size < len) slice + ByteArray(len - slice.size) else slice
        }
    }

    fun nextPart(): String {
        if (isSinglePart) return "ur:$type/${Bytewords.encode(message)}"
        seqNum++
        val idx = Fountain.chooseFragments(seqNum, seqLen, checksum)
        var mixed = ByteArray(fragments[0].size)
        for (i in idx) mixed = Fountain.xor(mixed, fragments[i])
        val part = URCBOR.Arr(listOf(
            URCBOR.Uint(seqNum.toULong()), URCBOR.Uint(seqLen.toULong()), URCBOR.Uint(message.size.toULong()),
            URCBOR.Uint(checksum.toULong()), URCBOR.Bytes(mixed),
        )).encoded()
        return "ur:$type/$seqNum-$seqLen/${Bytewords.encode(part)}"
    }
}

/** Collects scanned UR parts, in any order and with gaps, until the message is whole. */
class URDecoder {
    var type: String? = null; private set
    var result: ByteArray? = null; private set
    var expected = 0; private set
    private var messageLen = 0; private var checksum = 0u
    private val pure = HashMap<Int, ByteArray>()
    private var mixed = ArrayList<Pair<Set<Int>, ByteArray>>()
    private val seen = HashSet<Long>()

    val isComplete: Boolean get() = result != null
    val progress: Double get() = if (isComplete) 1.0 else if (expected == 0) 0.0 else minOf(0.99, pure.size.toDouble() / expected)

    fun receive(text: String): Boolean {
        val t = text.trim().lowercase()
        if (!t.startsWith("ur:")) return false
        val comps = t.substring(3).split("/")
        if (comps.size != 2 && comps.size != 3) return false
        type?.let { if (it != comps[0]) return false }
        if (comps.size == 2) {
            val d = Bytewords.decode(comps[1]) ?: return false
            type = comps[0]; result = d; expected = 1
            return true
        }
        val body = Bytewords.decode(comps[2]) ?: return false
        val a = URCBOR.decode(body)?.list ?: return false
        if (a.size != 5) return false
        val sn = a[0].uintValue ?: return false; val sl = a[1].uintValue ?: return false
        val ml = a[2].uintValue ?: return false; val cs = a[3].uintValue ?: return false
        val data = a[4].data ?: return false
        if (sl == 0uL || sl > 1024uL || sn == 0uL || sn > UInt.MAX_VALUE.toULong() || data.isEmpty()) return false
        if (expected == 0) { type = comps[0]; expected = sl.toInt(); messageLen = ml.toInt(); checksum = cs.toUInt() }
        if (expected != sl.toInt() || messageLen != ml.toInt() || checksum != cs.toUInt()) return false
        if (isComplete || seen.contains(sn.toLong())) return true
        seen.add(sn.toLong())
        add(Fountain.chooseFragments(sn.toLong(), expected, checksum).toSet(), data)
        if (pure.size == expected) {
            var msg = ByteArray(0)
            for (i in 0 until expected) msg += pure[i]!!
            msg = msg.copyOfRange(0, messageLen)
            if (Crc32.checksum(msg) == checksum) result = msg
            else { pure.clear(); mixed.clear(); seen.clear() }
        }
        return true
    }

    private fun add(indexes: Set<Int>, data: ByteArray) {
        val queue = ArrayList<Pair<Set<Int>, ByteArray>>(); queue.add(indexes to data)
        while (queue.isNotEmpty()) {
            val (idx0, d0) = queue.removeAt(queue.size - 1)
            var idx = idx0.toMutableSet(); var d = d0
            for (i in idx0) pure[i]?.let { d = Fountain.xor(d, it); idx.remove(i) }
            if (idx.isEmpty()) continue
            if (idx.size == 1) {
                val i = idx.first()
                if (pure[i] != null) continue
                pure[i] = d
                val rest = ArrayList<Pair<Set<Int>, ByteArray>>()
                for (m in mixed) if (m.first.contains(i)) queue.add(m) else rest.add(m)
                mixed = rest
            } else if (mixed.none { it.first == idx }) {
                mixed.add(idx to d)
            }
        }
    }
}
