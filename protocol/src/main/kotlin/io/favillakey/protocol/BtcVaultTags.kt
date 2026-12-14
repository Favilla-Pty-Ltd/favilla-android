// BtcVaultTags.kt - a quantum vault's second lock, V2: SegWit PQSB's lock with
// tags over groups (firmware issue #122, the KEY's docs/PQSB_SPLIT.md section 12).
// Twin of favilla-ios BitcoinCore/Sources/FavillaBitcoin/VaultTags.swift, which
// follows harness/pqsb_split/phone.py: tag_run, tag_solve, tag_arrangements,
// tag_assign. The lock-script side is in Vault.kt (tagScript); this is the
// spend-side combinatorics only. Nothing here needs a secret: the tags are
// found from the entries alone, and the KEY runs the same sums. A TEST: not reviewed.
package io.favillakey.protocol

object VaultTags {
    private val schedule: List<Char> = "AllBlCllllf".toList()
    private val names: List<Char> = listOf('A', 'B', 'C')
    private val sizes = listOf(3, 2, 2)                    // how many lookups each group's number is joined from
    private val N get() = VaultLock.TAG_ENTRIES
    private val H get() = VaultLock.TAG_POSITIONS
    private val G get() = VaultLock.TAG_GROUPS
    /** A spend is taken only if exactly this many arrangements of its openings and tags pass the script. */
    const val cap = 1

    /** One step of the schedule. kind: 'T' checks a group's tag, 'l' a lookup of the group on top, 'f' a lookup
     *  with a number of its own. above: the copies left above the pool. position: which opening (lookups only). */
    private class Event(val kind: Char, val group: Int, val above: Int, val position: Int)

    private class Plan(val events: List<Event>, val copies: List<IntArray>, val last: IntArray)

    /** The events, the positions of each group's copies, and the event of each group's last lookup. */
    private val plan: Plan by lazy {
        val stack = ArrayList<Pair<Int, Int>>()
        val events = ArrayList<Event>()
        var position = 0
        val copies = sizes.map { IntArray(it) { -1 } }
        val last = IntArray(sizes.size) { -1 }
        for ((i, c) in schedule.withIndex()) {
            val g = names.indexOf(c)
            if (g >= 0) {
                for (j in 0 until sizes[g]) stack.add(g to j)
                events.add(Event('T', g, stack.size, -1))
            } else if (c == 'l') {
                val top = stack.removeAt(stack.size - 1)
                events.add(Event('l', top.first, stack.size, position))
                copies[top.first][top.second] = position
                last[top.first] = i
                position += 1
            } else {
                events.add(Event('f', -1, stack.size, position))
                position += 1
            }
        }
        Plan(events, copies, last)
    }

    /** A group's joined number from the witness numbers of its lookups. */
    private fun join(g: Int, w: IntArray): Int {
        val c = plan.copies[g]
        return if (sizes[g] == 3) w[c[0]] - w[c[1]] + w[c[2]] else Math.abs(w[c[0]] - w[c[1]])
    }

    private fun wellFormed(entries: List<Int>): Boolean = entries.size == H && entries.all { it in 0 until N }

    /** The witness number of each position for these openings and these tags' entries, or null when an entry is not
     *  in the pool when wanted or a group's joined number does not point at its tag. The KEY runs the same. */
    fun run(entries: List<Int>, tags: List<Int>): IntArray? {
        if (!wellFormed(entries) || tags.size != G) return null
        val pool = ArrayList((0 until N).toList())
        val w = IntArray(H)
        val rank = IntArray(G); val aboveOf = IntArray(G)
        for ((i, e) in plan.events.withIndex()) {
            if (e.kind == 'T') {
                val r = pool.indexOf(tags[e.group]); if (r < 0) return null
                rank[e.group] = r; aboveOf[e.group] = e.above
                pool.removeAt(r)
            } else {
                val r = pool.indexOf(entries[e.position]); if (r < 0) return null
                w[e.position] = r + e.above
                pool.removeAt(r)
                if (e.kind == 'l' && i == plan.last[e.group]) {
                    if (join(e.group, w) - aboveOf[e.group] != rank[e.group]) return null
                }
            }
        }
        return w
    }

    /** The tags' entries (groups A, B, C) for openings by position, the first that fit, or null. */
    fun solve(entries: List<Int>): List<Int>? {
        if (!wellFormed(entries)) return null
        val opens = entries.toHashSet()
        val events = plan.events
        fun go(i: Int, pool: List<Int>, rank: IntArray, aboveOf: IntArray, w: IntArray, tags: IntArray): IntArray? {
            if (i == events.size) return tags
            val e = events[i]
            if (e.kind == 'T') {
                for ((r, t) in pool.withIndex()) {
                    if (t in opens) continue
                    val p2 = ArrayList(pool); p2.removeAt(r)
                    val rank2 = rank.copyOf(); val above2 = aboveOf.copyOf(); val tags2 = tags.copyOf()
                    rank2[e.group] = r; above2[e.group] = e.above; tags2[e.group] = t
                    go(i + 1, p2, rank2, above2, w, tags2)?.let { return it }
                }
                return null
            }
            val r = pool.indexOf(entries[e.position]); if (r < 0) return null
            val w2 = w.copyOf(); w2[e.position] = r + e.above
            val p2 = ArrayList(pool); p2.removeAt(r)
            if (e.kind == 'l' && i == plan.last[e.group]) {
                if (join(e.group, w2) - aboveOf[e.group] != rank[e.group]) return null
            }
            return go(i + 1, p2, rank, aboveOf, w2, tags)
        }
        val none = IntArray(G)
        return go(0, (0 until N).toList(), none, none, IntArray(H), IntArray(G) { -1 })?.toList()
    }

    /** How many (order of the openings, aim of the tags) the script takes with only these to show, counted to cap + 1. */
    fun arrangements(entries: List<Int>, tags: List<Int>, cap: Int = VaultTags.cap): Int {
        if (!wellFormed(entries) || tags.size != G) return 0
        val events = plan.events
        var found = 0
        fun go(i: Int, pool: List<Int>, usedOpen: Set<Int>, usedTag: Set<Int>, rank: IntArray, aboveOf: IntArray, w: IntArray) {
            if (found > cap) return
            if (i == events.size) { found += 1; return }
            val e = events[i]
            if (e.kind == 'T') {
                for (t in tags) {
                    if (t in usedTag) continue
                    val r = pool.indexOf(t); if (r < 0) continue
                    val p2 = ArrayList(pool); p2.removeAt(r)
                    val rank2 = rank.copyOf(); val above2 = aboveOf.copyOf()
                    rank2[e.group] = r; above2[e.group] = e.above
                    go(i + 1, p2, usedOpen, usedTag + t, rank2, above2, w)
                }
                return
            }
            for (o in entries) {
                if (o in usedOpen) continue
                val r = pool.indexOf(o); if (r < 0) continue
                val w2 = w.copyOf(); w2[e.position] = r + e.above
                if (e.kind == 'l' && i == plan.last[e.group]) {
                    if (join(e.group, w2) - aboveOf[e.group] != rank[e.group]) continue
                }
                val p2 = ArrayList(pool); p2.removeAt(r)
                go(i + 1, p2, usedOpen + o, usedTag, rank, aboveOf, w2)
            }
        }
        val none = IntArray(G)
        go(0, (0 until N).toList(), emptySet(), emptySet(), none, none, IntArray(H))
        return found
    }

    /** One entry a position, all distinct, with tags that fit and no more than the cap of arrangements left:
     *  the picks and the tags' entries, or null. */
    fun assign(cand: List<List<VaultSpend.Pick>>): Pair<List<VaultSpend.Pick>, List<Int>>? {
        if (cand.size != H) return null
        val out = ArrayList<VaultSpend.Pick>()
        fun go(i: Int): List<Int>? {
            if (i == H) {
                val entries = out.map { it.entry }
                val tags = solve(entries) ?: return null
                return if (arrangements(entries, tags) <= cap) tags else null
            }
            for (c in cand[i]) {
                if (out.any { it.entry == c.entry }) continue
                out.add(c)
                val got = go(i + 1)
                if (got != null) return got
                out.removeAt(out.size - 1)
            }
            return null
        }
        val tags = go(0) ?: return null
        return out.toList() to tags
    }
}
