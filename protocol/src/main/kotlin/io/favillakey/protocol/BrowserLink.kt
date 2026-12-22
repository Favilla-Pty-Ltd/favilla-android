// BrowserLink.kt - the browser link (firmware issue #136, 21 Dec 2026; the
// KEY's docs/BROWSER_LINK.md). Twin of favilla-ios
// BitcoinCore/Sources/FavillaBitcoin/BrowserLink.swift.
//
// A computer the KEY is not plugged into: the browser extension shows a QR, the
// phone scans it and asks the KEY, and the answer goes back to that browser as
// kind 28333 Nostr events, NIP-44 v2 encrypted between two one-time keys. This
// file is the phone's side with no screen, no network and no storage in it:
// read and check the QR, the six digits, the three messages. Both apps are held
// to the extension's own vectors (browser_link_vectors.json, the firmware's
// extension/link_vectors.json): never change the vectors to fit the code.
//
// Nothing is kept: the phone's key for a session lives in memory for that
// session, and a password passes through and is dropped.
package io.favillakey.protocol

object BrowserLink {
    const val KIND = 28333
    const val QR_TTL = 120L          // a QR runs out 2 minutes after it was made
    const val SKEW = 30L             // and may be at most 30 s ahead of the phone's clock
    const val SESSION_TTL = 300L     // the browser stops listening 5 minutes after the QR
    const val PREFIX = "favilla:link?"
    /** The camera form (22 Dec 2026, firmware issue #144): the same QR as a web
     *  link, so the phone's own camera opens the app. Everything after `#` is
     *  exactly what follows `favilla:link?`. Either prefix, exactly as written,
     *  and no other (no `www.`, no `http:`, no query). */
    const val WEB_PREFIX = "https://favillakey.io/link/#"

    const val OP_NEW = 1; const val OP_CHANGE = 2; const val OP_FILL = 3

    /** The reasons the extension knows; anything else it shows as "error". */
    val WHY = listOf("declined", "locked", "busy", "timeout", "no-login", "not-vault", "error")

    /** A QR that is not taken, with the reason in a word (for the log; the page has its own sentences). */
    class Refused(val why: String) : Exception(why)

    class Fields(
        val op: Int,
        val b: ByteArray,            // the browser's long-term public key (x-only, 32)
        val e: ByteArray,            // this session's public key (x-only, 32)
        val t: Long,                 // when the QR was made, Unix seconds
        val relays: List<String>,    // host names as written in the QR, no wss://
        val name: String,            // the browser's name for the pairing page, or empty
        val site: String,
        val user: String,            // or empty
    ) {
        val relayUrls: List<String> get() = relays.map { "wss://$it" }
    }

    private val RELAY = Regex("^[a-z0-9]([a-z0-9.-]{0,98}[a-z0-9])?(:[0-9]{1,5})?$")
    private fun plain(s: String): Boolean = s.all { it.code in 0x20..0x7E }

    /** base64url with no padding, as the extension reads it: only the alphabet, and a length that can be whole bytes. */
    internal fun unb64url(s: String): ByteArray? {
        if (s.length % 4 == 1) return null
        val out = java.io.ByteArrayOutputStream()
        var acc = 0; var bits = 0
        for (ch in s) {
            val v = when (ch) {
                in 'A'..'Z' -> ch - 'A'
                in 'a'..'z' -> ch - 'a' + 26
                in '0'..'9' -> ch - '0' + 52
                '-' -> 62
                '_' -> 63
                else -> return null
            }
            acc = (acc shl 6) or v; bits += 6
            if (bits >= 8) { bits -= 8; out.write((acc shr bits) and 0xFF) }
        }
        return out.toByteArray()
    }

    /** Percent-decoding, as decodeURIComponent, for text that must come out as printable ASCII. */
    private fun unpercent(s: String): String? {
        val out = StringBuilder()
        var i = 0
        while (i < s.length) {
            val ch = s[i]
            if (ch == '%') {
                if (i + 2 >= s.length) return null
                val hi = Character.digit(s[i + 1], 16); val lo = Character.digit(s[i + 2], 16)
                if (hi < 0 || lo < 0 || s[i + 1].code > 0x7F || s[i + 2].code > 0x7F) return null
                val v = hi * 16 + lo
                if (v !in 0x20..0x7E) return null      // anything else could not pass the printable-ASCII rule
                out.append(v.toChar()); i += 3
            } else { out.append(ch); i++ }
        }
        return out.toString()
    }

    /** What the browser key signs: SHA-256 of the nine lines. */
    fun digest(f: Fields): ByteArray =
        BtcHash.sha256(listOf("favilla-link-1", f.op.toString(), f.b.hex(), f.e.hex(), f.t.toString(), f.relays.joinToString(","), f.name, f.site, f.user)
            .joinToString("\n").toByteArray(Charsets.UTF_8))

    /** Read and check a scanned QR. Throws Refused unless every check passes. `now` is the phone's clock, Unix seconds. */
    fun readQr(uri: String, now: Long): Fields {
        val lead = listOf(PREFIX, WEB_PREFIX).firstOrNull { uri.startsWith(it) }
        if (uri.length > 1200 || lead == null) throw Refused("not a link QR")
        val q = HashMap<String, String>()
        for (kv in uri.substring(lead.length).split("&")) {
            val i = kv.indexOf('=')
            if (i < 1) throw Refused("bad field")
            val k = kv.substring(0, i)
            if (q.containsKey(k)) throw Refused("field twice")
            if (k.length != 1 || k[0] !in "vobetrnsug") throw Refused("unknown field")
            q[k] = kv.substring(i + 1)
        }
        if (q["v"] != "1") throw Refused("unknown version")
        val o = q["o"] ?: ""; val ts = q["t"] ?: ""
        if (o != "1" && o != "2" && o != "3") throw Refused("bad field")
        if (ts.length != 10 || !ts.all { it in '0'..'9' }) throw Refused("bad field")
        val b = unb64url(q["b"] ?: "") ?: throw Refused("bad base64")
        val e = unb64url(q["e"] ?: "") ?: throw Refused("bad base64")
        val g = unb64url(q["g"] ?: "") ?: throw Refused("bad base64")
        if (b.size != 32 || e.size != 32 || g.size != 64) throw Refused("bad key")
        val name = unpercent(q["n"] ?: "") ?: throw Refused("bad text")
        val site = unpercent(q["s"] ?: "") ?: throw Refused("bad text")
        val user = unpercent(q["u"] ?: "") ?: throw Refused("bad text")
        val t = ts.toLong()
        if (t < 1_700_000_000L || t > 4_102_444_800L) throw Refused("bad time")
        val relays = (q["r"] ?: "").split(",")
        if (relays.isEmpty() || relays.size > 4) throw Refused("bad relays")
        if (relays.any { !RELAY.matches(it) }) throw Refused("bad relay")
        if (site.trim().isEmpty() || site.length > 100 || !plain(site)) throw Refused("bad site")
        if (user.length > 100 || !plain(user)) throw Refused("bad user")
        if (name.length > 40 || !plain(name)) throw Refused("bad name")
        val f = Fields(o.toInt(), b, e, t, relays, name, site, user)
        if (!SchnorrEC.schnorrVerify(b, digest(f), g)) throw Refused("bad signature")
        if (now < t - SKEW) throw Refused("from the future")
        if (now > t + QR_TTL) throw Refused("expired")
        return f
    }

    /** The six digits both screens show: over the browser key, the session key and the phone's one-time key. */
    fun code(b: ByteArray, e: ByteArray, p: ByteArray): String {
        val h = BtcHash.sha256("FAVILLA-LINK-CODE-1".toByteArray(Charsets.UTF_8) + b + e + p)
        val n = (h.u8(0).toLong() shl 24) or (h.u8(1).toLong() shl 16) or (h.u8(2).toLong() shl 8) or h.u8(3).toLong()
        return "%06d".format(n % 1_000_000L)
    }

    // ---- The bodies, written out so they are the extension's JSON byte for byte

    /** The phone's name for the hello: printable ASCII, 40 at most. */
    fun phoneName(raw: String): String = raw.filter { it.code in 0x20..0x7E }.trim().take(40)

    fun helloBody(name: String): String = "{\"t\":\"hello\",\"v\":1,\"n\":" + LinkEvent.quote(phoneName(name)) + "}"

    /** The login for the page. `user` only when it differs from the QR's or the QR had none; `current` only for a change. */
    fun resultBody(password: String, user: String? = null, current: String? = null): String? {
        if (password.isEmpty() || password.length > 200) return null
        if (user != null && user.length > 100) return null
        if (current != null && (current.isEmpty() || current.length > 200)) return null
        var s = "{\"t\":\"result\",\"ok\":true,\"p\":" + LinkEvent.quote(password)
        if (user != null) s += ",\"u\":" + LinkEvent.quote(user)
        if (current != null) s += ",\"c\":" + LinkEvent.quote(current)
        return "$s}"
    }

    fun failedBody(why: String): String = "{\"t\":\"result\",\"ok\":false,\"why\":" + LinkEvent.quote(if (why in WHY) why else "error") + "}"

    // ---- Events

    /** One message: a kind 28333 event from `secret` to `to` (x-only), the body NIP-44 v2 encrypted. */
    fun seal(secret: ByteArray, to: ByteArray, body: String, now: Long,
             nonce: ByteArray = GiftWrap.systemRandom(32), aux: ByteArray = GiftWrap.systemRandom(32)): LinkEvent? {
        val key = Nip44.conversationKey(secret, to) ?: return null
        val content = runCatching { Nip44.encrypt(body, key, nonce) }.getOrNull() ?: return null
        return LinkEvent.signed(secret, now.toInt(), KIND, listOf(listOf("p", to.hex())), content, aux)
    }

    class Opened(val from: String, val at: Long, val body: Map<String, Any?>)

    /** Open an event addressed to `secret`'s key. null unless its kind, its one tag, its id, its signature and its JSON all hold. */
    fun open(secret: ByteArray, ev: LinkEvent): Opened? {
        if (ev.kind != KIND || ev.content.length > 8192) return null
        val me = SchnorrEC.xonly(secret)?.hex() ?: return null
        if (ev.tags.size != 1 || ev.tags[0].size != 2 || ev.tags[0][0] != "p" || ev.tags[0][1] != me) return null
        if (!ev.signatureHolds) return null
        val from = runCatching { ev.pubkey.unhex() }.getOrNull() ?: return null
        val key = Nip44.conversationKey(secret, from) ?: return null
        val text = runCatching { Nip44.decrypt(ev.content, key) }.getOrNull() ?: return null
        val body = MiniJson.obj(text) ?: return null
        if (body["t"] !is String) return null
        return Opened(ev.pubkey, ev.createdAt.toLong(), body)
    }

    /** The phone's side of one session: one key made for it, the hello, one result, and the browser's "done". */
    class Session(val fields: Fields, private val secret: ByteArray = freshSecret()) {
        val pub: ByteArray = SchnorrEC.xonly(secret) ?: error("the session key is out of range")
        val code: String = code(fields.b, fields.e, pub)
        private var sent = false
        private var finished = false

        fun hello(name: String, now: Long, nonce: ByteArray = GiftWrap.systemRandom(32), aux: ByteArray = GiftWrap.systemRandom(32)): LinkEvent? =
            seal(secret, fields.e, helloBody(name), now, nonce, aux)

        /** The one result of this session. A second call gives null: a session answers once. */
        fun result(body: String, now: Long, nonce: ByteArray = GiftWrap.systemRandom(32), aux: ByteArray = GiftWrap.systemRandom(32)): LinkEvent? {
            if (sent) return null
            val ev = seal(secret, fields.e, body, now, nonce, aux) ?: return null
            sent = true
            return ev
        }

        /** What to ask a relay for: messages to this session's phone key. */
        fun filter(): String = "{\"kinds\":[$KIND],\"#p\":[" + LinkEvent.quote(pub.hex()) + "],\"since\":" + (fields.t - 60) + "}"

        /** The browser's "done": how many boxes it filled. null for anything else: only this session's browser
         *  key counts, only after the result went out, only once, and only inside the session's time. */
        fun done(ev: LinkEvent, now: Long): Int? {
            if (!sent || finished || now > fields.t + SESSION_TTL + 60) return null
            val m = open(secret, ev) ?: return null
            if (m.from != fields.e.hex()) return null
            if (m.at < fields.t - 60 || m.at > fields.t + SESSION_TTL + 60) return null
            if (m.body["t"] != "done") return null
            val n = (m.body["filled"] as? Double) ?: return null
            if (n < 0 || n > 100 || n != Math.floor(n)) return null
            finished = true
            return n.toInt()
        }

        companion object {
            fun freshSecret(): ByteArray {
                repeat(8) { val s = GiftWrap.systemRandom(32); if (SchnorrEC.xonly(s) != null) return s }
                error("no random key")
            }
        }
    }

    // ---- Paired browsers: what the phone remembers (a key, a name, a date). Never a site, a username or a password.

    class Browser(val key: String, val name: String, val pairedAt: Long)

    /** One line per browser: key hex, the date, the name (printable ASCII, so no separator can be in it). */
    fun browsersText(list: List<Browser>): String = list.joinToString("\n") { it.key + "\t" + it.pairedAt + "\t" + it.name }

    fun browsers(text: String): List<Browser> = text.split("\n").mapNotNull { line ->
        val p = line.split("\t")
        val at = p.getOrNull(1)?.toLongOrNull()
        if (p.size == 3 && p[0].length == 64 && p[0].all { it in "0123456789abcdef" } && at != null && plain(p[2])) Browser(p[0], p[2].take(40), at) else null
    }

    /** What the page must do with a good QR before anything is asked of the KEY. */
    enum class Trust {
        KNOWN,       // a paired browser: the code is shown, no extra tap
        FIRST,       // no browser paired yet: the pairing page, the owner says the codes match
        UNKNOWN,     // browsers are paired and this is not one of them: the warning, hard to tap through
    }

    /** A saved password (op 3) never goes to a browser that is not already paired without the warning. */
    fun trust(f: Fields, paired: List<Browser>): Trust {
        val key = f.b.hex()
        if (paired.any { it.key == key }) return Trust.KNOWN
        return if (paired.isEmpty() && f.op != OP_FILL) Trust.FIRST else Trust.UNKNOWN
    }
}

/** What the browser link asks of the KEY (nothing new: FIND, FILL, GEN_PW, PW_SAVE, PW_RESULT), with each way
 *  it can stop as one of the extension's reasons. Twin of BrowserLinkJob.onKey in the iPhone app. */
object BrowserLinkKey {
    /** It will not happen: the reason for the browser, and the sentence for the phone. */
    class Stop(val reason: String, text: String) : KeyFailure(text)

    private const val VAULT = "The KEY is not in VAULT mode. Restart the KEY and choose VAULT, then make a new QR in the browser."
    private const val LOCKED = "The KEY is locked. Enter the VAULT PIN on the KEY, then make a new QR in the browser."

    private fun refusal(st: Int, what: String): Stop = when (st) {
        0x04 -> Stop("not-vault", VAULT)
        0x05 -> Stop("locked", LOCKED)
        0x06 -> Stop("busy", "The KEY is busy with another request. Finish it on the KEY, then make a new QR in the browser.")
        else -> Stop("error", what + " " + AppChannel.pwStatusText(st))
    }
    private fun status(a: AppChannel.Answer): Int = if (a.body.isEmpty()) 0xFF else a.body.u8(0)

    /** The whole of one op on an open VAULT session. `life` is HELLO's. `say` is given what to do on the KEY.
     *  Returns the result's body for the browser. The password is in that string and nowhere else. */
    suspend fun run(ch: KeyChannel, life: Int, f: BrowserLink.Fields, say: (String) -> Unit): String {
        if (life == 1) throw Stop("locked", LOCKED)
        if (life == 3 || life == 4) throw Stop("not-vault", VAULT)
        when (f.op) {
            BrowserLink.OP_FILL -> {
                val login = fill(ch, f, say, "The KEY shows ${f.site}. Press ENTER there to send this login to the browser.")
                return BrowserLink.resultBody(login.password, if (login.user != f.user) login.user else null)
                    ?: throw Stop("error", "That login is too long to send to the browser.")
            }
            BrowserLink.OP_CHANGE -> {
                // The page may ask for the current password, and the phone never holds one: the KEY sends it
                // first (one ENTER), then makes and saves the new one (a held ENTER).
                val login = fill(ch, f, say, "Step 1 of 2. The KEY shows ${f.site}. Press ENTER there to send the current password to the browser's form.")
                val entry = logins(ch, f.site).firstOrNull { it.user.equals(login.user, ignoreCase = true) }
                    ?: throw Stop("no-login", "The KEY has no login for ${f.site} to change.")
                val new = makeAndSave(ch, entry, entry.site, entry.user, say, "Step 2 of 2. The KEY shows CHANGE ENTRY for ${f.site}. Hold ENTER there to save the new password.")
                return BrowserLink.resultBody(new, if (login.user != f.user) login.user else null, login.password)
                    ?: throw Stop("error", "That login is too long to send to the browser.")
            }
            else -> {
                // A new login. If the KEY already has this site and username it is a change, the old one kept as an (old) copy.
                val entry = logins(ch, f.site).firstOrNull { it.user.equals(f.user, ignoreCase = true) }
                val site = entry?.site ?: Sites.family(f.site)
                val new = makeAndSave(ch, entry, site, entry?.user ?: f.user, say,
                    if (entry == null) "The KEY shows NEW ENTRY for $site. Hold ENTER there to save it."
                    else "The KEY already has this login, so it shows CHANGE ENTRY for $site. Hold ENTER there to save the new password.")
                return BrowserLink.resultBody(new) ?: throw Stop("error", "The new password could not be sent to the browser.")
            }
        }
    }

    /** This site's logins on the KEY (FIND): the same family, old copies left out. */
    private suspend fun logins(ch: KeyChannel, site: String): List<AppChannel.ListEntry> {
        val a = ch.request(AppChannel.C_FIND, AppChannel.findBody(site), timeoutMs = 8000)
        if (a.rsp == AppChannel.R_ERR) throw if (status(a) == 0x07) Stop("error", "This needs newer KEY firmware (11gm or later).") else refusal(status(a), "The KEY would not look up this site.")
        if (a.rsp != AppChannel.R_FIND) throw Stop("error", "This needs newer KEY firmware (11gm or later).")
        val page = try { AppChannel.parseFind(a.body) } catch (e: BodyStatus) { throw refusal(e.status, "The KEY would not look up this site.") } catch (e: BodyMalformed) {
            throw Stop("error", "The KEY's answer couldn't be read.")
        }
        return page.hits.filterIndexed { i, e -> e.id != null && !e.site.endsWith(" (old)") && (page.scores[i] >= 2 || Sites.sameFamily(e.site, site)) }
    }

    /** FILL: the KEY shows the site, the owner picks the login and presses ENTER. */
    private suspend fun fill(ch: KeyChannel, f: BrowserLink.Fields, say: (String) -> Unit, ask: String): AppChannel.Login {
        val ack = ch.request(AppChannel.C_FILL, AppChannel.fillBody(f.site, f.user))
        if (ack.rsp == AppChannel.R_ERR) throw refusal(status(ack), "The KEY refused.")
        var a = ack
        if (ack.rsp == AppChannel.R_ACK) {
            if (status(ack) != 0x00) throw refusal(status(ack), "The KEY refused.")
            say(ask)
            a = ch.later(ack, 125_000)
        }
        if (a.rsp != AppChannel.R_LOGIN) throw Stop("error", "The KEY's answer couldn't be read.")
        try { return AppChannel.parseFill(a.body) } catch (e: BodyStatus) {
            throw when (e.status) {
                0x02 -> Stop("declined", "Cancelled on the KEY, or nobody pressed ENTER in time. Nothing was sent.")
                0x03 -> Stop("no-login", "The KEY has no saved login for ${f.site}.")
                else -> refusal(e.status, "The KEY refused.")
            }
        } catch (e: BodyMalformed) { throw Stop("error", "The KEY's answer couldn't be read.") }
    }

    /** GEN_PW, then PW_SAVE and the owner's held ENTER. The new password, in memory only. */
    private suspend fun makeAndSave(ch: KeyChannel, entry: AppChannel.ListEntry?, site: String, user: String, say: (String) -> Unit, ask: String): String {
        val g = ch.request(AppChannel.C_GEN_PW, AppChannel.genPwBody(), timeoutMs = 8000)
        if (g.rsp == AppChannel.R_ERR) throw if (status(g) == 0x07) Stop("error", "This KEY can't make passwords for the app yet: it needs firmware 11bi.") else refusal(status(g), "The KEY would not make a password.")
        if (g.rsp != AppChannel.R_GEN_PW) throw Stop("error", "The KEY's answer couldn't be read.")
        val pass = try { AppChannel.parseGenPw(g.body) } catch (e: BodyStatus) { throw Stop("error", AppChannel.genPwStatusText(e.status)) }
        // A change keeps the old password as an "(old)" copy; if the KEY already holds one for this login (0x17), without.
        var flags: Int? = if (entry != null) 0x01 else null
        for (round in 0 until 2) {
            val body = try { AppChannel.pwSaveBody(entry?.id, site, user, pass, "", flags) } catch (e: AppChannel.PwFieldProblem) { throw Stop("error", e.text) }
            val a = ch.request(AppChannel.C_PW_SAVE, body, timeoutMs = 10_000)
            if (a.rsp != AppChannel.R_ACK || status(a) != 0x00) throw refusal(status(a), "The KEY would not save it.")
            say(ask)
            var again = false
            for (i in 0 until 170) {
                kotlinx.coroutines.delay(1000)
                val r0 = ch.request(AppChannel.C_PW_RESULT, timeoutMs = 6000)
                val r = (if (r0.rsp == AppChannel.R_ACK) AppChannel.parsePwResult(r0.body) else null) ?: continue
                when (r.state) {
                    0 -> continue
                    1 -> return pass
                    2 -> throw Stop("declined", "Cancelled on the KEY. Nothing was changed.")
                    3 -> throw Stop("timeout", "No answer on the KEY in time. Nothing was changed.")
                    5 -> {
                        if (r.reason == 0x17 && flags != null && round == 0) { flags = null; again = true; break }
                        throw Stop("error", AppChannel.pwFailedText(r.reason))
                    }
                    else -> throw Stop("error", "The KEY lost the request. Nothing was changed.")
                }
            }
            if (!again) throw Stop("timeout", "No answer on the KEY in time. Nothing was changed.")
        }
        throw Stop("error", "The KEY would not save the new password.")
    }
}
