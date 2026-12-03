// Sites.kt - how a site's name is compared with the KEY's entries.
// The twin of family/host in the iPhone app's Shared/NewPassword.swift.
package io.favillakey.protocol

object Sites {
    /** The host the KEY lists a site under: lower case, no scheme, no "www.", no port or path. */
    fun host(s: String): String {
        var h = s.trim().lowercase()
        val i = h.indexOf("://")
        if (i >= 0) h = h.substring(i + 3)
        h = h.substringBefore('/').substringBefore('?').substringBefore('#')
        if (h.contains('@')) h = h.substringAfterLast('@')
        if (h.startsWith("[")) h = h.substringBefore(']').removePrefix("[")        // an IPv6 address keeps its colons
        else if (h.count { it == ':' } == 1) h = h.substringBefore(':')
        if (h.startsWith("www.")) h = h.substring(4)
        return h
    }

    /** The registrable name of a site, by the KEY's own rule (login_qr.h savedName):
     *  "google.com" for accounts.google.com, "bbc.co.uk" for www.bbc.co.uk. An
     *  address or a name with no dot is kept whole. One login is one family. */
    fun family(s: String): String {
        val h = host(s)
        val lab = h.split('.')
        if (lab.size < 2 || lab.any { it.isEmpty() } || h.all { it.isDigit() || it == '.' } || h.contains(':')) return h
        var m = lab.size - 2
        if (lab.size >= 3 && lab[lab.size - 1].length == 2 && lab[lab.size - 2].length <= 3) m = lab.size - 3
        return lab.subList(m, lab.size).joinToString(".")
    }

    fun sameFamily(a: String, b: String): Boolean = family(a) == family(b)

    /** The one of a login's names (its site, then its websites) that already covers a new
     *  website: the same registrable name, as the KEY's PW_ALSO rules. null: it would be new. */
    fun covering(names: List<String>, website: String): String? {
        val f = family(website)
        if (f.isEmpty()) return null
        return names.firstOrNull { family(it) == f }
    }

    /** A best guess at an Android app's site from its package name, for an app
     *  that asks for a password without saying which site it belongs to:
     *  "com.example.android" -> "example.com". null when the name has no such shape. */
    fun fromPackage(pkg: String): String? {
        val lab = pkg.lowercase().split('.')
        if (lab.size < 2 || lab.any { it.isEmpty() }) return null
        val tlds = setOf("com", "org", "net", "io", "app", "co", "me", "dev", "au", "uk", "de", "fr", "nl", "us", "ca", "ch", "se", "no", "jp")
        if (lab[0] !in tlds) return null
        if (lab[0].length == 2 && lab.size >= 3 && lab[1] in setOf("co", "com", "org", "net")) return "${lab[2]}.${lab[1]}.${lab[0]}"
        return "${lab[1]}.${lab[0]}"
    }
}
