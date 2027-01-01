// Accounts.kt - how the KEY's list becomes the rows of the Accounts page.
// Display only: nothing here changes what the KEY holds.
// The twin of the grouping and VaultHealth in the iPhone app's App/AccountsView.swift.
package io.favillakey.protocol

object Accounts {
    const val OLD_SUFFIX = " (old)"

    /** An old copy the KEY kept on a change: "<site> (old)". Shown under its login, not as a row. */
    fun isOld(e: AppChannel.ListEntry): Boolean = e.site.endsWith(OLD_SUFFIX)
    /** An old copy with no login of the same site (less the tag) and username left on the list. */
    fun isOrphan(e: AppChannel.ListEntry, all: List<AppChannel.ListEntry>): Boolean =
        !e.passkey && isOld(e) && all.none { !it.passkey && !isOld(it) && it.site == e.site.removeSuffix(OLD_SUFFIX) && it.user == e.user }
    /** The logins whose new password is waiting to be confirmed, each with the old copy the KEY kept. */
    fun waiting(all: List<AppChannel.ListEntry>): List<Pair<AppChannel.ListEntry, AppChannel.ListEntry>> =
        all.filter { !it.passkey && !isOld(it) }.mapNotNull { e ->
            all.firstOrNull { o -> !o.passkey && isOld(o) && o.id != null && o.site.removeSuffix(OLD_SUFFIX) == e.site && o.user == e.user }?.let { e to it }
        }

    /** Passkeys of one account: the same site and the same user handle. A passkey
     *  with no account name takes the name of another with its handle. */
    class PasskeyGroup(val site: String, var name: String, val keys: MutableList<AppChannel.ListEntry>) {
        val id: String get() = site + "|" + (keys.firstOrNull()?.userHandle ?: ByteArray(0)).hex()
    }

    fun passkeyGroups(all: List<AppChannel.ListEntry>): List<PasskeyGroup> {
        val by = LinkedHashMap<String, PasskeyGroup>()
        for (k in all) {
            if (!k.passkey) continue
            val g = PasskeyGroup(Sites.host(k.site), k.user, mutableListOf(k))
            val have = by[g.id]
            if (have != null) {
                have.keys.add(k)
                if (have.name.isEmpty()) have.name = k.user
            } else by[g.id] = g
        }
        return by.values.toList()
    }

    /** Whether a login is on this site: its name or one of its websites, the same host or a parent of it. */
    fun covers(e: AppChannel.ListEntry, site: String): Boolean {
        val h = Sites.host(site)
        return (listOf(e.site) + (e.websites ?: emptyList())).map { Sites.host(it) }.any { h == it || h.endsWith(".$it") || it.endsWith(".$h") }
    }

    /** One row of the page: a password login with its passkeys, or passkeys alone. */
    class Row(val login: AppChannel.ListEntry?, val passkeys: List<AppChannel.ListEntry>, val site: String, val user: String)

    class Page(val logins: List<Row>, val passkeyOnly: List<Row>)

    /** One account, one row (firmware issue #110): a site's passkeys with the same
     *  user handle are one account and sit with the password login whose username
     *  is their account name; passkeys with no such login get a row of their own. */
    fun page(all: List<AppChannel.ListEntry>): Page {
        // An old copy sits under its login, not as a row. One whose login is gone holds the only password
        // for its site, so it is a row of its own (firmware issue #184: it used to be nowhere on the page).
        val logins = all.filter { !it.passkey && (!isOld(it) || isOrphan(it, all)) }
        val groups = passkeyGroups(all)
        fun loginOf(g: PasskeyGroup): AppChannel.ListEntry? =
            if (g.name.isEmpty()) null else logins.firstOrNull { it.user.equals(g.name, ignoreCase = true) && covers(it, g.site) }
        val owner = groups.associateWith { loginOf(it) }
        val rows = logins.map { e -> Row(e, owner.filter { it.value === e }.keys.flatMap { it.keys }, e.site, e.user) }
        val alone = groups.filter { owner[it] == null }.map { Row(null, it.keys, it.site, it.name) }
        return Page(rows, alone)
    }

    /** What the top of the list counts. Strong is the KEY's own score of Strong, on a
     *  password that is not reused, not in a breach, and has been checked against
     *  breaches: an unchecked password does not count as strong. */
    class VaultHealth(entries: List<AppChannel.ListEntry>) {
        val total = entries.size
        val strong = entries.count { it.health?.let(::isStrong) == true }
        val attention = entries.count { needsAttention(it.health) }
        val unchecked = entries.count { it.health?.checked == false }
        val strongShare: Double get() = if (total > 0) strong.toDouble() / total else 0.0
    }

    fun isStrong(h: AppChannel.Health): Boolean = h.strength == 3 && !h.reused && !h.breached && h.checked
    fun needsAttention(h: AppChannel.Health?): Boolean = h != null && (h.breached || h.reused || h.strength == 1)

    /** The word on a row for its health; null for a strong, checked password (a tick). */
    fun verdict(h: AppChannel.Health?): String? = when {
        h == null -> null
        h.breached -> "Breached"
        h.reused -> "Reused"
        h.strength == 1 -> "Weak"
        !h.checked -> "Not checked"
        h.strength == 2 -> "Fair"
        else -> null
    }
}
