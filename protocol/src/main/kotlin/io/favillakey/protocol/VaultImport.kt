// VaultImport.kt - planning and parsing for bringing passwords and one-time
// codes onto the KEY (IMPORT, KEY 11bf/11bh, issue #36). The twin of the iPhone
// app's Shared/VaultImport.swift. Everything here is pure and tested on Linux;
// the import-window loop (BEGIN/ITEM/STATUS/END) and the file picker live in
// the app module.
package io.favillakey.protocol

import java.net.URI

object VaultImport {

    enum class Kind { PASSWORD, CODE }

    const val MAX_ITEMS = 300   // the G0's import budget per window
    const val KEPT_RESULT = 0x17 // already on the KEY: kept, not replaced (11bh)

    class Item(
        val kind: Kind,
        val site: String,
        val user: String,
        val pass: String = "",
        var note: String = "",
        val digits: Int = 6,
        val period: Int = 30,
        val secret: ByteArray = ByteArray(0),
        var noteCut: Boolean = false,
        var siteOverride: String? = null,   // the merged main name, applied late
    ) {
        val realSite: String get() = siteOverride ?: site
        val label: String get() = if (user.isEmpty()) realSite else "$realSite ($user)"

        /** The IMPORT_ITEM body before encryption. */
        fun body(): ByteArray {
            val out = ArrayList<Byte>()
            fun put(s: String) { val b = s.toByteArray(); out.add(b.size.toByte()); out.addAll(b.toList()) }
            when (kind) {
                Kind.PASSWORD -> { out.add(0x01); put(realSite); put(user); put(pass); put(note) }
                Kind.CODE -> {
                    out.add(0x02); put(realSite); put(user)
                    out.add(digits.toByte()); out.add(period.toByte())
                    out.add(secret.size.toByte()); out.addAll(secret.toList())
                }
            }
            return out.toByteArray()
        }
    }

    class Skipped(val label: String, val why: String)

    class Plan(val source: String = "", val items: MutableList<Item> = ArrayList(), val skipped: MutableList<Skipped> = ArrayList()) {
        val passwords: Int get() = items.count { it.kind == Kind.PASSWORD }
        val codes: Int get() = items.count { it.kind == Kind.CODE }
        val cutNotes: Int get() = items.count { it.noteCut }
    }

    class Row(var url: String = "", var name: String = "", var user: String = "", var pass: String = "", var note: String = "", var otp: String = "")

    /** What's already on the KEY, from LIST: site and username, and whether the
     *  site has a code linked. */
    class OnKey {
        val pairs = HashSet<String>()
        val codeSites = HashSet<String>()
        constructor()
        constructor(entries: List<AppChannel.ListEntry>) {
            for (e in entries) {
                pairs.add(key(e.site, e.user))
                for (w in e.websites ?: emptyList()) pairs.add(key(w, e.user))
                if (e.health?.hasCode == true) codeSites.add(e.site.lowercase())
            }
        }
    }

    fun key(site: String, user: String): String = Sites.family(site) + "\u0001" + user.lowercase()

    fun bytes(s: String): Int = s.toByteArray().size

    fun plan(rows: List<Row>, source: String, onKey: OnKey): Plan {
        val p = Plan(source)
        val seen = HashSet(onKey.pairs); val codeSeen = HashSet(onKey.codeSites)
        val taken = HashMap<String, MutableList<Triple<String, Int, String>>>() // key -> (pass, item index, site)
        val merged = sortedMapOf<Int, String>()
        for (r in rows) {
            val site = normSite(r.url, r.name)
            val label = if (r.user.isEmpty()) (site.ifEmpty { "(no name)" }) else "${site.ifEmpty { "(no name)" }} (${r.user})"
            var passwordSite: String? = null
            if (r.pass.isEmpty()) {
                if (r.otp.isEmpty()) p.skipped.add(Skipped(label, "no password"))
            } else {
                val why = fitWhy(site, r.user, r.pass)
                val k = key(site, r.user)
                if (why != null) {
                    p.skipped.add(Skipped(label, why))
                } else if (seen.contains(k)) {
                    p.skipped.add(Skipped(label, "already on the KEY")); passwordSite = site
                } else {
                    val twin = taken[k]?.firstOrNull { it.first == r.pass }
                    if (twin != null) {
                        p.skipped.add(Skipped(label, "same login as ${twin.third}"))
                        merged[twin.second] = Sites.family(site)
                        passwordSite = p.items[twin.second].site
                    } else if (taken[k]?.any { it.third.lowercase() == site.lowercase() } == true) {
                        p.skipped.add(Skipped(label, "listed twice with different passwords: the first is kept")); passwordSite = site
                    } else {
                        val room = minOf(AppChannel.PW_FIELD_MAX, AppChannel.PW_ALL_MAX - bytes(site) - bytes(r.user) - bytes(r.pass))
                        val (note, cut) = fitNote(r.note.replace("\r\n", "\n").replace("\r", "\n"), room)
                        val it = Item(Kind.PASSWORD, site, r.user, r.pass, note = note, noteCut = cut)
                        p.items.add(it)
                        taken.getOrPut(k) { ArrayList() }.add(Triple(r.pass, p.items.size - 1, site))
                        passwordSite = site
                    }
                }
            }
            val otp = r.otp.trim()
            if (otp.isEmpty()) continue
            val codeLabel = "$label, code"
            when (val o = parseOtp(otp)) {
                is Otp.Failure -> p.skipped.add(Skipped(codeLabel, o.why))
                is Otp.Success -> {
                    val c = o.totp
                    val s = passwordSite ?: site
                    val account = if (r.user.isEmpty()) c.account else r.user
                    when {
                        s.isEmpty() -> p.skipped.add(Skipped(codeLabel, "no site"))
                        bytes(s) > AppChannel.PW_SITE_MAX || bytes(account) > AppChannel.PW_FIELD_MAX || !AppChannel.pwTextOK(s) || !AppChannel.pwTextOK(account) ->
                            p.skipped.add(Skipped(codeLabel, "too long for the KEY"))
                        codeSeen.contains(s.lowercase()) -> p.skipped.add(Skipped(codeLabel, "a code for this site is already on the KEY"))
                        else -> { p.items.add(Item(Kind.CODE, s, account, digits = c.digits, period = c.period, secret = c.secret)); codeSeen.add(s.lowercase()) }
                    }
                }
            }
        }
        // An entry that stands for several of a site's addresses takes the site's main name.
        for ((i, main) in merged) {
            val it = p.items[i]
            if (main == it.realSite || fitWhy(main, it.user, it.pass) != null) continue
            if (p.items.any { x -> x.kind == Kind.PASSWORD && x.realSite.lowercase() == main && x.user.lowercase() == it.user.lowercase() }) continue
            for (k in p.items.indices) if (p.items[k].kind == Kind.CODE && p.items[k].realSite == it.realSite) p.items[k].siteOverride = main
            it.siteOverride = main
        }
        if (p.items.size > MAX_ITEMS) {
            for (it in p.items.subList(MAX_ITEMS, p.items.size)) p.skipped.add(Skipped(it.label + (if (it.kind == Kind.CODE) ", code" else ""), "over the 300 the KEY takes in one import"))
            while (p.items.size > MAX_ITEMS) p.items.removeAt(p.items.size - 1)
        }
        return p
    }

    /** Why one password can't go in, or null. */
    fun fitWhy(site: String, user: String, pass: String): String? {
        if (site.isEmpty()) return "no site"
        if (bytes(site) > AppChannel.PW_SITE_MAX) return "site too long"
        if (bytes(user) > AppChannel.PW_FIELD_MAX) return "username too long"
        if (bytes(pass) > AppChannel.PW_FIELD_MAX) return "password too long (128 bytes at most)"
        if (bytes(site) + bytes(user) + bytes(pass) > AppChannel.PW_ALL_MAX) return "too long for the KEY"
        if (!AppChannel.pwTextOK(site) || !AppChannel.pwTextOK(user) || !AppChannel.pwTextOK(pass)) return "has a character the KEY can't store"
        return null
    }

    /** A note that fits in room bytes, line breaks to " / ", long ones cut with "...". */
    fun fitNote(n: String, room: Int): Pair<String, Boolean> {
        var t = n.replace("\n", " / ")
        t = t.filter { it.code >= 0x20 && !(it.code in 0x7F..0x9F) }
        if (bytes(t) <= room) return t to false
        if (room < 3) return "" to true
        while (bytes(t) > room - 3) t = t.dropLast(1)
        return (t + "...") to true
    }

    /** The host of a login's URL, lower case, without "www."; else the name; else the URL. */
    fun normSite(url: String, name: String): String {
        val u = url.trim().split(' ', ',', '\n', '\t').firstOrNull() ?: ""
        if (u.isNotEmpty()) {
            val full = if (Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://").containsMatchIn(u)) u else "https://$u"
            try {
                val uri = URI(full)
                val scheme = uri.scheme?.lowercase()
                val host = uri.host?.lowercase()
                if ((scheme == "http" || scheme == "https") && !host.isNullOrEmpty())
                    return if (host.startsWith("www.")) host.drop(4) else host
            } catch (e: Exception) { }
        }
        val n = name.trim()
        return if (n.isEmpty()) u else n
    }

    // ---- One-time codes

    class Totp(val digits: Int, val period: Int, val secret: ByteArray, val account: String)
    sealed class Otp {
        class Success(val totp: Totp) : Otp()
        class Failure(val why: String) : Otp()
    }

    fun parseOtp(s: String): Otp {
        if (s.lowercase().startsWith("otpauth://")) {
            val uri = try { URI(s) } catch (e: Exception) { return Otp.Failure("one-time code link couldn't be read") }
            val host = uri.host?.lowercase()
            if (host != "totp") return Otp.Failure(if (host == "hotp") "counter-based (HOTP) code: the KEY takes time-based codes only" else "one-time code of an unknown type")
            val q = HashMap<String, String>()
            for (pair in (uri.rawQuery ?: "").split('&')) {
                val eq = pair.indexOf('='); if (eq < 0) continue
                q[pair.substring(0, eq).lowercase()] = urlDecode(pair.substring(eq + 1))
            }
            val alg = (q["algorithm"] ?: "SHA1").uppercase()
            if (alg != "SHA1") return Otp.Failure("$alg code: the KEY takes SHA1 codes only")
            val digits = q["digits"]?.toIntOrNull() ?: 6
            val period = q["period"]?.toIntOrNull() ?: 30
            if (digits !in 6..8) return Otp.Failure("$digits-digit code: the KEY takes 6 to 8")
            if (period !in 1..255) return Otp.Failure("code period of $period s: the KEY takes 1 to 255")
            val sec = base32(q["secret"] ?: "")
            if (sec == null || sec.size !in 1..64) return Otp.Failure("one-time code secret couldn't be read")
            var label = uri.path?.removePrefix("/") ?: ""
            val colon = label.indexOf(':'); if (colon >= 0) label = label.substring(colon + 1)
            return Otp.Success(Totp(digits, period, sec, label.trim()))
        }
        if (s.lowercase().startsWith("steam://")) return Otp.Failure("Steam code: the KEY takes standard codes only")
        val sec = base32(s)
        if (sec == null || sec.size !in 1..64) return Otp.Failure("one-time code secret couldn't be read")
        return Otp.Success(Totp(6, 30, sec, ""))
    }

    private fun urlDecode(s: String): String = try { java.net.URLDecoder.decode(s, "UTF-8") } catch (e: Exception) { s }

    /** RFC 4648 base32, any case, spaces, dashes and padding ignored. */
    fun base32(s: String): ByteArray? {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
        val map = HashMap<Char, Int>(); for ((i, c) in alphabet.withIndex()) map[c] = i
        val out = ArrayList<Byte>(); var buf = 0L; var bits = 0
        for (ch in s.uppercase()) {
            if (ch == '=' || ch == ' ' || ch == '-') continue
            val v = map[ch] ?: return null
            buf = (buf shl 5) or v.toLong(); bits += 5
            if (bits >= 8) { bits -= 8; out.add(((buf shr bits) and 0xFF).toByte()) }
        }
        return if (out.isEmpty()) null else out.toByteArray()
    }

    // ---- CSV

    /** RFC 4180: quoted fields with "" for a quote, CR, LF or CRLF rows. */
    fun csv(text: String): List<List<String>> {
        val rows = ArrayList<List<String>>(); var row = ArrayList<String>(); val f = StringBuilder()
        var q = false; var fresh = true
        val cs = (if (text.startsWith("﻿")) text.drop(1) else text)
        var i = 0
        fun endRow() { row.add(f.toString()); f.clear(); fresh = true; if (row.size > 1 || row.firstOrNull() != "") rows.add(row); row = ArrayList() }
        while (i < cs.length) {
            val c = cs[i]
            if (q) {
                if (c == '"') { if (i + 1 < cs.length && cs[i + 1] == '"') { f.append('"'); i++ } else q = false }
                else f.append(c)
            } else if (c == '"' && fresh) { q = true; fresh = false }
            else if (c == ',') { row.add(f.toString()); f.clear(); fresh = true }
            else if (c == '\n' || c == '\r') {
                endRow()
                if (c == '\r' && i + 1 < cs.length && cs[i + 1] == '\n') i++
            } else { f.append(c); fresh = false }
            i++
        }
        if (f.isNotEmpty() || row.isNotEmpty()) { row.add(f.toString()); if (row.size > 1 || row.firstOrNull() != "") rows.add(row) }
        return rows
    }

    private val columns = mapOf(
        "url" to listOf("url", "login_uri", "web site", "website", "login url", "uri", "urls"),
        "name" to listOf("name", "title", "account", "item name"),
        "user" to listOf("username", "login_username", "login name", "user name", "email", "login"),
        "pass" to listOf("password", "login_password"),
        "note" to listOf("note", "notes", "comments", "extra"),
        "otp" to listOf("otpauth", "login_totp", "totp", "otp", "one-time password", "otp auth"),
    )

    /** Rows from a CSV export, and what made it. null: no password column. */
    fun rows(csvText: String): Pair<String, List<Row>>? {
        val all = csv(csvText)
        val head = all.firstOrNull() ?: return null
        val h = head.map { it.trim().lowercase() }
        fun col(k: String): Int { for (n in columns[k] ?: emptyList()) { val i = h.indexOf(n); if (i >= 0) return i }; return -1 }
        val url = col("url"); val name = col("name"); val user = col("user"); val pass = col("pass"); val note = col("note"); val otp = col("otp")
        if (pass < 0) return null
        val em = h.indexOf("email")
        val source = when {
            h.contains("login_uri") -> "Bitwarden"
            h.contains("otpauth") && h.contains("title") -> if (h.contains("archived")) "1Password" else "Apple Passwords"
            h.contains("httprealm") -> "Firefox"
            h.contains("group") && h.contains("title") -> "KeePassXC"
            h.contains("name") && h.contains("url") -> "Chrome"
            else -> "a CSV file"
        }
        val typeCol = h.indexOf("type")
        val out = ArrayList<Row>()
        for (r in all.drop(1)) {
            fun g(i: Int) = if (i in 0 until r.size) r[i] else ""
            if (source == "Bitwarden" && typeCol >= 0 && g(typeCol).isNotEmpty() && g(typeCol) != "login") continue
            val row = Row(g(url), g(name), g(user), g(pass), g(note), g(otp))
            if (em >= 0 && em != user && g(em).isNotEmpty() && g(em) != row.user) {
                if (row.user.isEmpty()) row.user = g(em) else row.note = "Email: " + g(em) + (if (row.note.isEmpty()) "" else "\n" + row.note)
            }
            out.add(row)
        }
        return source to out
    }

    // ---- The KEY's answers

    /** IMPORT_STATUS (11bh): [state][reason][saved u16][failed u16][last]
     *  then optionally [queued][kept u16][done u16][n][n results]. */
    class Status(
        val state: Int, val reason: Int, val saved: Int, val failed: Int, val last: Int,
        val ext: Boolean = false, val queued: Int = 0, val kept: Int = 0, val done: Int = 0, val results: List<Int> = emptyList(),
    )

    fun parseStatus(b: ByteArray): Status? {
        if (b.size < 7) return null
        var ext = false; var queued = 0; var kept = 0; var done = 0; var results: List<Int> = emptyList()
        if (b.size >= 13) {
            val n = b.u8(12)
            if (b.size >= 13 + n) {
                ext = true; queued = b.u8(7); kept = b.u8(8) or (b.u8(9) shl 8); done = b.u8(10) or (b.u8(11) shl 8)
                results = (0 until n).map { b.u8(13 + it) }
            }
        }
        return Status(b.u8(0), b.u8(1), b.u8(2) or (b.u8(3) shl 8), b.u8(4) or (b.u8(5) shl 8), b.u8(6), ext, queued, kept, done, results)
    }

    fun reasonText(r: Int, closed: Boolean): String = when (r) {
        0x00 -> if (closed) "The import was ended." else "The KEY didn't open the import."
        0x02 -> if (closed) "Closed with BACK on the KEY." else "Cancelled on the KEY (BACK, or 90 s on the PIN screen)."
        0x05 -> "The KEY locked."
        0x06 -> "A sign-in on a website took the KEY's screen. Try again."
        0x0E -> "The KEY's signer chip refused to open the import."
        0x13 -> "The KEY allows one import per power-on. Restart the KEY, then try again."
        0x15 -> "Three wrong PINs on the KEY. Restart the KEY, then try again."
        0x16 -> "Closed after 10 minutes with nothing sent."
        else -> "The KEY answered 0x%02X.".format(r)
    }

    fun itemText(s: Int): String = when (s) {
        0x00 -> "saved"
        0x17 -> "already on the KEY (kept)"
        0x04 -> "the KEY's signer chip is too old for one-time codes"
        0x07 -> "the KEY couldn't read it"
        0x0E -> "the KEY couldn't seal or store it"
        0x10 -> "the KEY is full"
        0x12 -> "too long for the KEY"
        0x14 -> "the import window had closed"
        else -> "the KEY answered 0x%02X".format(s)
    }

    fun beginText(s: Int): String = when (s) {
        0x04 -> "This KEY can't import: it needs signer chip firmware v19 and a vault set up."
        0x05 -> "Your KEY is locked. Enter the VAULT PIN on the KEY, then try again."
        0x06 -> "The KEY is busy with a save, a delete or another import. Finish it on the KEY first."
        0x13 -> "The KEY allows one import per power-on. Restart the KEY, then try again."
        else -> "The KEY answered 0x%02X.".format(s)
    }
}
