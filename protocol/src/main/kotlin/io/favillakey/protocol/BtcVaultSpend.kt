// BtcVaultSpend.kt - spending a quantum-safe vault (firmware issue #115; the
// KEY's harness/pqsb_split/phone.py Spend, which this follows, and g0/src/pqv.c
// for what the KEY checks and sends back). Twin of favilla-ios
// BitcoinCore/Sources/FavillaBitcoin/VaultSpend.swift.
//
// The phone tries versions of the transaction (the locktime, and outside it the
// sequence) until the vault's secrets line up, judged on the coarse values
// alone; it keeps only clear passes. The KEY checks with the whole numbers and
// returns the openings ("FVPW"); `checked` proves every one against the lock and
// the exact transaction before anything is broadcast.
package io.favillakey.protocol

class VaultSpend private constructor(
    val lock: VaultLock,
    val prev: ByteArray,            // the coin's txid, internal byte order
    val vout: Long,
    val amount: Long,
    val outputs: List<TxOut>,
    private val layout: List<Int>,
    private val table: List<Triple<U256, Int, Int>>,   // sorted by v: t_lo = d + v for that entry and sign
    private val coarse: List<U256>,                    // each coarse value << 204
) {
    data class Pick(val entry: Int, val sign: Int)      // sign +1 or -1

    sealed class Problem : Exception() {
        object NotAnAnswer : Problem(); object Shape : Problem(); class Index(val i: Int) : Problem()
        class Opening(val i: Int) : Problem(); class Tag(val i: Int) : Problem(); class Length(val i: Int) : Problem()
        class Signature(val i: Int) : Problem(); object Cosignature : Problem(); object Solution : Problem()
        object DepositId : Problem(); object DepositOutput : Problem(); object DepositAmount : Problem(); object TooBig : Problem()
        object NotASearchAnswer : Problem(); object NewerSearchAnswer : Problem(); object OtherVault : Problem()
        object TimeLocked : Problem(); object DoesNotOpen : Problem(); object OtherPicks : Problem()
    }

    var sequence: Long = noRelative or 1L
    var locktime: Long = locktimeStart

    private fun withSeqLt(seq: Long, lt: Long): VaultSpend =
        VaultSpend(lock, prev, vout, amount, outputs, layout, table, coarse).also { it.sequence = seq; it.locktime = lt }

    // MARK: The transaction's digests

    private val outs: ByteArray get() { var b = ByteArray(0); for (o in outputs) b += le64(o.value) + varint(o.script.size) + o.script; return b }

    /** The BIP-143 preimage of input 0 up to the locktime, with the script code from `at`. */
    private fun preimageHead(at: Int): ByteArray {
        val code = lock.script.copyOfRange(at, lock.script.size)
        val outpoint = prev + le32(vout)
        var p = le32(2) + BtcHash.sha256d(outpoint) + BtcHash.sha256d(le32(sequence)) + outpoint
        p += varint(code.size) + code + le64(amount) + le32(sequence) + BtcHash.sha256d(outs)
        return p
    }
    private val tail: ByteArray get() = le32(locktime) + le32(1)

    /** The ten digests, one for each place the script separates its code. */
    fun digests(): List<ByteArray> = lock.codes.map { BtcHash.sha256d(preimageHead(it) + tail) }

    // MARK: The test on coarse values (the KEY runs the same one)

    /** The entries and signs that pass on coarse values alone at a position with this d. */
    private fun candidates(d: U256, D: Int): List<Pick> {
        val n = Secp256k1.n
        val (a, L) = bounds(D)
        val w = pow2(P)
        val out = ArrayList<Pick>()
        val windows = listOf(
            U256.subb(a, w).first to L,
            U256.subb(U256.subb(n, L).first, w).first to U256.subb(n, a).first,
        )
        for ((lo, hi) in windows) {
            val vlo = Secp256k1.N.sub(lo, d); val vhi = Secp256k1.N.sub(hi, d)
            val spans = if (lessOrEqual(vlo, vhi)) listOf(vlo to vhi)
            else listOf(vlo to U256.subb(n, U256.one).first, U256.zero to vhi)
            for ((x, y) in spans) {
                var loI = 0; var hiI = table.size
                while (loI < hiI) { val mid = (loI + hiI) / 2; if (U256.less(table[mid].first, x)) loI = mid + 1 else hiI = mid }
                var i = loI
                while (i < table.size && lessOrEqual(table[i].first, y)) {
                    val t = table[i]
                    if (coarseTest(d, t.third, coarse[t.second], D) == 1) out.add(Pick(t.second, t.third))
                    i += 1
                }
            }
        }
        return out
    }

    // MARK: Picks and pins (V1)

    private fun solveAssign(cand: List<List<Pick>>): List<Pick>? {
        val out = ArrayList<Pick>()
        fun go(i: Int): Boolean {
            if (i == VaultLock.POSITIONS) {
                val entries = out.map { it.entry }
                val got = picks(entries) ?: return false
                return arrangements(entries, got.second) <= cutoff
            }
            for (c in cand[i]) {
                if (out.any { it.entry == c.entry }) continue
                out.add(c)
                if (go(i + 1)) return true
                out.removeAt(out.size - 1)
            }
            return false
        }
        return if (go(0)) out.toList() else null
    }

    /** The whole check at this sequence and locktime: the picks (nine for V1, eight for V2) if the transaction passes
     *  everywhere. For V2 a pass also needs tags that fit and exactly one arrangement left (VaultTags). */
    fun solve(): List<Pick>? {
        val z = digests()
        val cand = ArrayList<List<Pick>>()
        for (i in 0 until lock.h) {
            val c = candidates(difference(z[i], z[i + 1]), layout[i])
            if (c.isEmpty()) return null
            cand.add(c)
        }
        return if (lock.tagged) VaultTags.assign(cand)?.first else solveAssign(cand)
    }

    private val first: Int get() = layout.indices.minByOrNull { layout[it] } ?: 0
    private val strictest: Int get() = layout[first]
    private val sortedTops: List<ULong> get() = table.map { it.first.l[3] }

    /** Search this sequence number's locktimes on the processor (the tests' level 64). Sets the locktime and returns
     *  the picks and how many were tried, or null. */
    fun search(sq: Long, limit: Long = locktimeCount, stop: () -> Boolean = { false }): Pair<List<Pick>, Int>? {
        sequence = noRelative or sq
        val f = first
        var tries = 0
        var k = 0L
        while (k < limit) {
            if (k and 0xfffL == 0L && stop()) return null
            tries += 1
            val lt = locktimeStart + k
            locktime = lt
            val z1 = BtcHash.sha256d(preimageHead(lock.codes[f]) + tail)
            val z0 = BtcHash.sha256d(preimageHead(lock.codes[f + 1]) + tail)
            if (candidates(difference(z1, z0), layout[f]).isNotEmpty()) solve()?.let { return it to tries }
            k += 1
        }
        return null
    }

    // MARK: The request to the KEY, and its answer

    /** Whether the sequence and locktime are the only kind the KEY signs: no relative lock, and a locktime long
     *  past, so the payment can be mined at once. */
    val isTimely: Boolean get() =
        (sequence and noRelative) != 0L && locktime >= locktimeStart && locktime - locktimeStart < locktimeCount

    /** "FVPS" v2: what the KEY scans. The v1 request with version 2, then the deposit transaction, so the KEY proves
     *  the amount itself. Checked here first, as the KEY will. */
    fun request(sol: List<Pick>, deposit: ByteArray): ByteArray {
        val tx = BitcoinTx.parse(deposit)
        if (tx == null || !tx.txidWire.contentEquals(prev)) throw Problem.DepositId
        if (vout >= tx.outputs.size || !tx.outputs[vout.toInt()].script.contentEquals(lock.scriptPubKey)) throw Problem.DepositOutput
        if (tx.outputs[vout.toInt()].value != amount) throw Problem.DepositAmount
        val b = request(sol)
        b[4] = 2
        if (deposit.size > 0xffff || b.size + 2 + deposit.size + 3 > keyMessageMax) throw Problem.TooBig
        return b + byteArrayOf((deposit.size and 0xff).toByte(), (deposit.size shr 8).toByte()) + deposit
    }

    /** "FVPS" v1: what the KEY's signer is handed, and what its never-twice record is the SHA-256 of. */
    fun request(sol: List<Pick>): ByteArray {
        var b = "FVPS".toByteArray(Charsets.US_ASCII) + byteArrayOf(1, lock.levelByte.toByte()) + le32(lock.index) + lock.program
        b += prev + le32(vout) + le64(amount) + le32(sequence) + le32(locktime)
        b += byteArrayOf(outputs.size.toByte())
        for (o in outputs) { b += le64(o.value) + byteArrayOf(o.script.size.toByte()) + o.script }
        for (p in sol) b += byteArrayOf(p.entry.toByte(), if (p.sign == 1) 0 else 1)
        if (lock.tagged) VaultTags.solve(sol.map { it.entry })?.let { tags -> for (t in tags) b += byteArrayOf(t.toByte()) }
        return b
    }

    /** The signed transaction: these items with the script appended as the witness. */
    fun transaction(items: List<ByteArray>): ByteArray {
        val all = items + listOf(lock.script)
        var tx = le32(2) + byteArrayOf(0x00, 0x01, 0x01) + prev + le32(vout) + byteArrayOf(0x00)
        tx += le32(sequence) + byteArrayOf(outputs.size.toByte()) + outs
        tx += varint(all.size)
        for (x in all) tx += varint(x.size) + x
        return tx + le32(locktime)
    }

    /** Every check before broadcasting (issue #115 item 7), against this transaction and the picks that were sent.
     *  Returns the signed transaction; throws at the first thing that does not hold. */
    fun checked(answer: ByteArray, sol: List<Pick>): ByteArray {
        val H = lock.h; val K = if (lock.tagged) 0 else VaultLock.PINNED; val gG = VaultLock.TAG_GROUPS
        val items = items(answer)
        if (sol.size != H || !isTimely || solve() == null) throw Problem.Solution
        val entries = sol.map { it.entry }
        var numbers: IntArray; var pins = IntArray(0)
        var k = 1
        if (lock.tagged) {
            val tags = VaultTags.solve(entries) ?: throw Problem.Solution
            val w = VaultTags.run(entries, tags) ?: throw Problem.Solution
            if (VaultTags.arrangements(entries, tags) > VaultTags.cap) throw Problem.Solution
            if (items.size != 1 + gG + H * 5) throw Problem.Shape
            for (g in 0 until gG) {
                if (items[k].size != 32 || !BtcHash.ripemd160(items[k]).contentEquals(lock.commitments[tags[g]])) throw Problem.Tag(g)
                k += 1
            }
            numbers = w
        } else {
            val got = picks(entries) ?: throw Problem.Solution
            if (items.size != 1 + H * 5 + K) throw Problem.Shape
            numbers = got.first.toIntArray(); pins = got.second.toIntArray()
        }
        val z = digests()
        for (i in H - 1 downTo 0) {
            var tag: ByteArray? = null
            if (i < K) { tag = items[k]; k += 1 }
            val tT = items[k]; val tA = items[k + 1]; val sigma = items[k + 2]; val tB = items[k + 3]; val idx = items[k + 4]
            k += 5
            val want = if (numbers[i] == 0) ByteArray(0) else byteArrayOf(numbers[i].toByte())
            if (numbers[i] < 0 || numbers[i] >= 128 || !idx.contentEquals(want)) throw Problem.Index(i)
            if (!BtcHash.hash160(sigma).contentEquals(lock.commitments[sol[i].entry])) throw Problem.Opening(i)
            if (tag != null) { if (tag.size != 32 || !BtcHash.ripemd160(tag).contentEquals(lock.commitments[pins[i]])) throw Problem.Tag(i) }
            if (tT.size != layout[i]) throw Problem.Length(i)
            if (tA.size != 33 || tB.size != 33 ||
                !signatureHolds(sigma, tA, z[i]) || !signatureHolds(tT, tB, z[i]) ||
                !signatureHolds(sigma, tB, z[i + 1]) || !signatureHolds(tT, tA, z[i + 1])) throw Problem.Signature(i)
        }
        if (!signatureHolds(items[0], lock.pub, z[H])) throw Problem.Cosignature
        return transaction(items)
    }

    // MARK: Search on another computer (firmware issue #120, the KEY's docs/PQSB_SPLIT.md 4.7)

    /** The search job ("FVSJ" v1) for a computer with a graphics card: the public lock and this payment. */
    fun job(): ByteArray {
        val fvpl = lock.serialized
        var b = "FVSJ".toByteArray(Charsets.US_ASCII) + byteArrayOf(1, (fvpl.size and 0xff).toByte(), (fvpl.size shr 8).toByte()) + fvpl
        b += prev + le32(vout) + le64(amount)
        b += byteArrayOf(outputs.size.toByte())
        for (o in outputs) { b += le64(o.value) + byteArrayOf(o.script.size.toByte()) + o.script }
        return b
    }

    /** The computer's answer ("FVSR" v1, 35 bytes) for this spend at its sequence and locktime (here for the tests). */
    fun searchAnswer(sol: List<Pick>): ByteArray {
        var b = "FVSR".toByteArray(Charsets.US_ASCII) + byteArrayOf(1) + lock.program.copyOfRange(0, 4) + le32(sequence) + le32(locktime)
        for (p in sol) b += byteArrayOf(p.entry.toByte(), if (p.sign == 1) 0 else 1)
        return b
    }

    /** A computer's answer, checked against this phone's own payment before any request is made. Nothing in it is
     *  trusted. Returns this spend at the answer's sequence and locktime, with the picks. */
    fun taking(searchAnswer: ByteArray): Pair<VaultSpend, List<Pick>> {
        val b = searchAnswer; val H = lock.h
        if (b.size != 17 + 2 * H || !b.copyOfRange(0, 4).contentEquals("FVSR".toByteArray(Charsets.US_ASCII))) throw Problem.NotASearchAnswer
        if (b[4].toInt() != 1) throw Problem.NewerSearchAnswer
        if (!b.copyOfRange(5, 9).contentEquals(lock.program.copyOfRange(0, 4))) throw Problem.OtherVault
        val s = withSeqLt(u32(b, 9), u32(b, 13))
        if (!s.isTimely) throw Problem.TimeLocked
        val sol = ArrayList<Pick>()
        for (i in 0 until H) {
            val entry = b.u8(17 + 2 * i); val sign = b.u8(18 + 2 * i)
            if (entry >= lock.n || sign > 1) throw Problem.NotASearchAnswer
            sol.add(Pick(entry, if (sign == 0) 1 else -1))
        }
        val mine = s.solve() ?: throw Problem.DoesNotOpen
        if (mine != sol) throw Problem.OtherPicks
        return s to sol
    }

    /** The kernel's input for the current sequence number (the GPU sieve; here it is checked against solve). */
    fun kernel(): VaultKernel {
        val f = first
        val top = sortedTops
        return VaultKernel(
            VaultKernel.half(preimageHead(lock.codes[f])), VaultKernel.half(preimageHead(lock.codes[f + 1])),
            8 * (strictest - 28) - 192,
            top.map { (it shr 32).toUInt() }.toUIntArray(), top.map { (it and 0xffffffffuL).toUInt() }.toUIntArray(),
        )
    }

    /** The exact quick test for one locktime at the current sequence (what the kernel's sieve is checked against). */
    fun passesExactly(lt: Long): Boolean {
        val f = first
        val tailLt = le32(lt) + le32(1)
        val z1 = BtcHash.sha256d(preimageHead(lock.codes[f]) + tailLt)
        val z0 = BtcHash.sha256d(preimageHead(lock.codes[f + 1]) + tailLt)
        return candidates(difference(z1, z0), strictest).isNotEmpty()
    }

    companion object {
        const val keyMessageMax = 4095; const val keyPartsMax = 32
        const val noRelative = 0x80000000L
        const val locktimeStart = 500_000_000L        // times from 1985: always in the past
        const val locktimeCount = 1L shl 29
        private const val P = 204; private const val cutoff = 120

        fun make(lock: VaultLock, prev: ByteArray, vout: Long, amount: Long, outputs: List<TxOut>): VaultSpend? {
            val layout = VaultLock.layouts[lock.levelByte] ?: return null
            if (prev.size != 32 || outputs.size !in 1..2 || layout.size != lock.h || !outputs.all { it.script.size < 76 }) return null
            val n = Secp256k1.n; val w = U256.subb(pow2(P), U256.one).first
            val tab = ArrayList<Triple<U256, Int, Int>>(); val tops = ArrayList<U256>()
            for ((j, c) in lock.coarse.withIndex()) {
                val top = c.fold(0uL) { a, b -> (a shl 8) or (b.toULong() and 0xFFuL) }
                val slo = U256(ulongArrayOf(0u, 0u, 0u, top shl 12))    // c << 204 (c is 51 bits)
                tops.add(slo)
                tab.add(Triple(slo, j, 1))
                tab.add(Triple(U256.subb(n, U256.addc(slo, w).first).first, j, -1))
            }
            tab.sortWith { x, y -> if (U256.less(x.first, y.first)) -1 else if (U256.less(y.first, x.first)) 1 else 0 }
            return VaultSpend(lock, prev, vout, amount, outputs, layout, tab, tops)
        }

        private fun pow2(bit: Int): U256 { val l = ulongArrayOf(0u, 0u, 0u, 0u); l[bit / 64] = 1uL shl (bit % 64); return U256(l) }
        private fun lessOrEqual(a: U256, b: U256): Boolean = !U256.less(b, a)
        /** The interval a position's t must fall in: [a, L], or its mirror [n - L, n - a]. */
        private fun bounds(D: Int): Pair<U256, U256> {
            val b = D - 28
            return pow2(8 * b - 9) to U256.subb(pow2(8 * b - 1), U256.one).first
        }

        private fun varint(n: Int): ByteArray = if (n < 0xfd) byteArrayOf(n.toByte()) else byteArrayOf(0xfd.toByte(), (n and 0xff).toByte(), (n shr 8).toByte())
        internal fun le32(v: Long): ByteArray = ByteArray(4) { ((v shr (8 * it)) and 0xFF).toByte() }
        internal fun le64(v: Long): ByteArray = ByteArray(8) { ((v shr (8 * it)) and 0xFF).toByte() }
        private fun u32(b: ByteArray, k: Int): Long { var v = 0L; for (n in 0 until 4) v = v or (b.u8(k + n).toLong() shl (8 * n)); return v }
        private fun u64(b: ByteArray, k: Int): Long { var v = 0L; for (n in 0 until 8) v = v or (b.u8(k + n).toLong() shl (8 * n)); return v }

        /** d = 2 (z0 - z1) mod n for a position, from its digest (z1) and the next (z0). */
        private fun difference(z1: ByteArray, z0: ByteArray): U256 {
            val a = Secp256k1.N.reduce(U256.be(z1) ?: U256.zero)
            val b = Secp256k1.N.reduce(U256.be(z0) ?: U256.zero)
            val df = Secp256k1.N.sub(b, a)
            return Secp256k1.N.add(df, df)
        }

        /** 1: every value in the coarse interval passes. 0: none does. -1: undecided. */
        private fun coarseTest(d: U256, sign: Int, slo: U256, D: Int): Int {
            val n = Secp256k1.n
            val w = U256.subb(pow2(P), U256.one).first
            val tlo = if (sign == 1) Secp256k1.N.add(d, slo) else Secp256k1.N.sub(d, U256.addc(slo, w).first)
            val (thi, carry) = U256.addc(tlo, w)
            if (carry || !U256.less(thi, n)) return 0
            val (a, L) = bounds(D)
            val nL = U256.subb(n, L).first; val na = U256.subb(n, a).first
            if ((lessOrEqual(a, tlo) && lessOrEqual(thi, L)) || (lessOrEqual(nL, tlo) && lessOrEqual(thi, na))) return 1
            if ((U256.less(thi, a) || U256.less(L, tlo)) && (U256.less(thi, nL) || U256.less(na, tlo))) return 0
            return -1
        }

        /** The index each entry is picked by, and the entries the first four positions pin, as the script counts them. */
        private fun picks(entries: List<Int>): Pair<List<Int>, List<Int>>? {
            val pool = ArrayList((0 until VaultLock.ENTRIES).toList())
            val idx = ArrayList<Int>(); val tags = ArrayList<Int>()
            for ((i, e) in entries.withIndex()) {
                val d = pool.indexOf(e); if (d < 0) return null
                pool.removeAt(d); idx.add(d)
                if (i < VaultLock.PINNED) {
                    if (d + i >= pool.size || entries.subList(i + 1, entries.size).contains(pool[d + i])) return null
                    tags.add(pool.removeAt(d + i))
                }
            }
            return idx to tags
        }

        private fun arrangements(gates: List<Int>, tags: List<Int>, used: Set<Int> = emptySet(), shown: Set<Int> = emptySet()): Int {
            val i = used.size
            if (i == VaultLock.PINNED) {
                var f = 1
                for (x in 2..(VaultLock.POSITIONS - VaultLock.PINNED)) f *= x
                return f
            }
            val gone = used + shown; val tagSet = tags.toSet() - shown
            var total = 0
            for (g in gates.toSet() - used) {
                var at = g + 1; var skip = i
                while (at < VaultLock.ENTRIES && (gone.contains(at) || skip > 0)) {
                    if (!gone.contains(at)) skip -= 1
                    at += 1
                }
                if (at < VaultLock.ENTRIES && tagSet.contains(at)) total += arrangements(gates, tags, used + g, shown + at)
            }
            return total
        }

        private fun signatureHolds(sig: ByteArray, pub: ByteArray, z: ByteArray): Boolean {
            if (sig.isEmpty() || sig.last().toInt() and 0xFF != 0x01) return false
            val rs = Secp256k1.parseDER(sig.copyOfRange(0, sig.size - 1)) ?: return false
            return Secp256k1.verify(pub, z, rs.first, rs.second)
        }

        /** The KEY's "FVPW" answer as witness items, bottom first, without the script. */
        fun items(answer: ByteArray): List<ByteArray> {
            val a = answer
            if (a.size < 6 || !a.copyOfRange(0, 4).contentEquals("FVPW".toByteArray(Charsets.US_ASCII)) || a[4].toInt() != 1) throw Problem.NotAnAnswer
            var k = 6; val items = ArrayList<ByteArray>()
            for (unused in 0 until a.u8(5)) {
                if (k >= a.size || k + 1 + a.u8(k) > a.size) throw Problem.Shape
                items.add(a.copyOfRange(k + 1, k + 1 + a.u8(k))); k += 1 + a.u8(k)
            }
            if (k != a.size) throw Problem.Shape
            return items
        }

        /** A kept request ("FVPS" v2, or the v1 part alone) read back: the spend, its picks, and the deposit. */
        fun read(lock: VaultLock, request: ByteArray): Triple<VaultSpend, List<Pick>, ByteArray?>? {
            val b = request
            if (b.size <= 95 || !b.copyOfRange(0, 4).contentEquals("FVPS".toByteArray(Charsets.US_ASCII)) ||
                (b[4].toInt() != 1 && b[4].toInt() != 2) || b.u8(5) != lock.levelByte ||
                u32(b, 6) != lock.index || !b.copyOfRange(10, 42).contentEquals(lock.program)) return null
            var k = 95
            val outs = ArrayList<TxOut>()
            for (unused in 0 until b.u8(94)) {
                if (k + 9 > b.size || k + 9 + b.u8(k + 8) > b.size) return null
                outs.add(TxOut(u64(b, k), b.copyOfRange(k + 9, k + 9 + b.u8(k + 8)))); k += 9 + b.u8(k + 8)
            }
            val H = lock.h
            if (b.size < k + 2 * H) return null
            val picksOut = ArrayList<Pick>()
            for (i in 0 until H) picksOut.add(Pick(b.u8(k + 2 * i), if (b.u8(k + 2 * i + 1) == 0) 1 else -1))
            k += 2 * H
            if (lock.tagged) {
                val gG = VaultLock.TAG_GROUPS
                val tags = VaultTags.solve(picksOut.map { it.entry }) ?: return null
                if (b.size < k + gG || tags != (0 until gG).map { b.u8(k + it) }) return null
                k += gG
            }
            var deposit: ByteArray? = null
            if (b[4].toInt() == 2) {
                if (k + 2 > b.size || k + 2 + (b.u8(k) or (b.u8(k + 1) shl 8)) != b.size) return null
                deposit = b.copyOfRange(k + 2, b.size)
            } else if (k != b.size) return null
            val s = make(lock, b.copyOfRange(42, 74), u32(b, 74), u64(b, 78), outs) ?: return null
            s.sequence = u32(b, 86); s.locktime = u32(b, 90)
            if (!s.isTimely) return null
            return Triple(s, picksOut, deposit)
        }

        /** A job read back (what the computer does; here for the tests). */
        fun readJob(job: ByteArray, levels: Set<Int> = VaultLock.keyLevels): VaultSpend? {
            val b = job
            if (b.size < 8 || !b.copyOfRange(0, 4).contentEquals("FVSJ".toByteArray(Charsets.US_ASCII)) || b[4].toInt() != 1) return null
            var k = 7 + (b.u8(5) or (b.u8(6) shl 8))
            if (b.size < k + 45) return null
            val lock = runCatching { VaultLock.read(b.copyOfRange(7, k), levels) }.getOrNull() ?: return null
            val prev = b.copyOfRange(k, k + 32); val vout = u32(b, k + 32); val amount = u64(b, k + 36); val nOut = b.u8(k + 44)
            k += 45
            if (nOut !in 1..2) return null
            val outs = ArrayList<TxOut>()
            for (unused in 0 until nOut) {
                if (k + 9 > b.size || b.u8(k + 8) > 34 || k + 9 + b.u8(k + 8) > b.size) return null
                outs.add(TxOut(u64(b, k), b.copyOfRange(k + 9, k + 9 + b.u8(k + 8)))); k += 9 + b.u8(k + 8)
            }
            var left = amount
            for (o in outs) { if (o.value > left) return null; left -= o.value }
            if (k != b.size) return null
            return make(lock, prev, vout, amount, outs)
        }

        /** The spend's size in virtual bytes for these outputs (the co-signature taken at its longest), for the fee. */
        fun vsize(lock: VaultLock, outputs: List<TxOut>): Int {
            val layout = VaultLock.layouts[lock.levelByte] ?: return 0
            val base = 4 + 1 + 41 + 1 + outputs.sumOf { 9 + it.script.size } + 4
            var witness = 2 + 1 + (1 + 73) + (3 + lock.script.size)
            if (lock.tagged) witness += VaultLock.TAG_GROUPS * 33                 // V2: one tag a group
            for ((i, D) in layout.withIndex()) witness += (1 + D) + 34 + 61 + 34 + 2 + (if (!lock.tagged && i < VaultLock.PINNED) 33 else 0)
            return (base * 4 + witness + 3) / 4
        }
    }
}
