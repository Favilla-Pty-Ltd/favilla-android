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
    /** Page by page (firmware issue #145): one scan, then the browser asks for each page's boxes in turn. */
    const val OP_PAGES = 4
    /** What a page can ask for, and how many asks one session takes. */
    val ASKS = listOf("user", "login", "code", "new", "change")
    const val MAX_ASKS = 8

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
        if (o != "1" && o != "2" && o != "3" && o != "4") throw Refused("bad field")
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

    /** A saved password (op 3, and op 4, which can ask for one) never goes to a browser that is not already
     *  paired without the warning. */
    fun trust(f: Fields, paired: List<Browser>): Trust {
        val key = f.b.hex()
        if (paired.any { it.key == key }) return Trust.KNOWN
        return if (paired.isEmpty() && f.op != OP_FILL && f.op != OP_PAGES) Trust.FIRST else Trust.UNKNOWN
    }

    // ---- Page by page (op 4, firmware issue #145): the phone's side

    /** What the browser asks for the page in front of the owner. `user` is null when the ask gave none. */
    class Ask(val i: Int, val what: String, val user: String?)

    private val DIGITS = Regex("^[0-9]{6,8}$")

    /** The answer to one ask, carrying what its page asked for and nothing more (the browser refuses any
     *  other field). null when a field is missing, too long, or not this page's. For `user` the answer is the
     *  username alone: the password the KEY sent with it is never given to this function. */
    fun gotBody(i: Int, what: String, user: String? = null, password: String? = null, current: String? = null, code: String? = null): String? {
        fun ok(s: String?, max: Int) = s != null && s.isNotEmpty() && s.length <= max
        val head = "{\"t\":\"got\",\"i\":$i,\"ok\":true"
        fun u() = if (user != null) ",\"u\":" + LinkEvent.quote(user) else ""
        if (user != null && !ok(user, 100)) return null
        return when (what) {
            "user" -> if (ok(user, 100) && password == null && current == null && code == null) head + u() + "}" else null
            "login" -> if (ok(password, 200) && current == null && code == null) head + ",\"p\":" + LinkEvent.quote(password!!) + u() + "}" else null
            "code" -> if (code != null && DIGITS.matches(code) && user == null && password == null && current == null) head + ",\"o\":" + LinkEvent.quote(code) + "}" else null
            "new" -> if (ok(password, 200) && user == null && current == null && code == null) head + ",\"p\":" + LinkEvent.quote(password!!) + "}" else null
            "change" -> if (ok(password, 200) && ok(current, 200) && code == null) head + ",\"p\":" + LinkEvent.quote(password!!) + ",\"c\":" + LinkEvent.quote(current!!) + u() + "}" else null
            else -> null
        }
    }

    /** It will not happen for this page. The session stays open. */
    fun gotFailed(i: Int, why: String): String = "{\"t\":\"got\",\"i\":$i,\"ok\":false,\"why\":" + LinkEvent.quote(if (why in WHY) why else "error") + "}"

    const val END_BODY = "{\"t\":\"end\"}"

    /** The phone's side of a page-by-page session: one key made for it, the hello, then each ask taken once
     *  and in order, one at a time, 8 at most, until `end` or 5 minutes after the QR was made. Only this
     *  session's browser key counts. Anything that does not open, verify and fit is ignored without a word. */
    class Pages(val fields: Fields, private val secret: ByteArray = Session.freshSecret()) {
        val pub: ByteArray = SchnorrEC.xonly(secret) ?: error("the session key is out of range")
        val code: String = code(fields.b, fields.e, pub)
        var over = false
            private set
        /** The ask that is open (taken, not yet answered), or null. */
        var waiting: Ask? = null
            private set
        private var taken = 0        // the highest i taken
        private var answered = 0     // the highest i answered
        private var filledFor = 0    // the highest i the browser said it filled

        sealed class Step {
            class Asked(val ask: Ask) : Step()
            class Done(val i: Int, val filled: Int) : Step()
            object End : Step()
        }

        fun late(now: Long): Boolean = now > fields.t + SESSION_TTL

        fun hello(name: String, now: Long, nonce: ByteArray = GiftWrap.systemRandom(32), aux: ByteArray = GiftWrap.systemRandom(32)): LinkEvent? =
            seal(secret, fields.e, helloBody(name), now, nonce, aux)

        fun filter(): String = "{\"kinds\":[$KIND],\"#p\":[" + LinkEvent.quote(pub.hex()) + "],\"since\":" + (fields.t - 60) + "}"

        private fun whole(v: Any?): Int? = (v as? Double)?.takeIf { it == Math.floor(it) && it >= 0 && it <= 1000 }?.toInt()

        /** One event from a relay. null for anything that is not this session's next step. */
        fun feed(ev: LinkEvent, now: Long): Step? {
            if (over || late(now)) return null
            val m = open(secret, ev) ?: return null
            if (m.from != fields.e.hex()) return null
            if (m.at < fields.t - 60 || m.at > fields.t + SESSION_TTL + 60) return null
            when (m.body["t"]) {
                "end" -> { over = true; waiting = null; return Step.End }
                "ask" -> {
                    if (waiting != null) return null                                   // one at a time
                    val i = whole(m.body["i"]) ?: return null
                    if (i != taken + 1 || i > MAX_ASKS) return null                    // once, and in order
                    val w = m.body["w"] as? String ?: return null
                    if (w !in ASKS) return null
                    val u = m.body["u"]
                    if (u != null && (u !is String || u.isEmpty() || u.length > 100 || !plain(u))) return null
                    if (w == "new" && u == null) return null
                    taken = i
                    val ask = Ask(i, w, u as String?)
                    waiting = ask
                    return Step.Asked(ask)
                }
                "done" -> {
                    val i = whole(m.body["i"]) ?: return null
                    val n = whole(m.body["filled"]) ?: return null
                    if (i != answered || i <= filledFor || n > 100) return null
                    filledFor = i
                    return Step.Done(i, n)
                }
                else -> return null
            }
        }

        /** The answer to the open ask, once. `body` is gotBody's or gotFailed's for the same i. */
        fun got(i: Int, body: String, now: Long, nonce: ByteArray = GiftWrap.systemRandom(32), aux: ByteArray = GiftWrap.systemRandom(32)): LinkEvent? {
            if (over || waiting?.i != i) return null
            val ev = seal(secret, fields.e, body, now, nonce, aux) ?: return null
            waiting = null; answered = i
            return ev
        }

        /** The owner's Stop, or the phone giving up: once, and nothing after it counts. */
        fun end(now: Long, nonce: ByteArray = GiftWrap.systemRandom(32), aux: ByteArray = GiftWrap.systemRandom(32)): LinkEvent? {
            if (over) return null
            over = true; waiting = null
            return seal(secret, fields.e, END_BODY, now, nonce, aux)
        }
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

    /** One page of op 4 (firmware issue #145) on an open VAULT session: the `got` body for the browser. A
     *  Stop here answers this page with its reason and leaves the session open for the next ask. For `user`
     *  the KEY's answer has the password in it: it is dropped here and goes nowhere. */
    suspend fun page(ch: KeyChannel, life: Int, f: BrowserLink.Fields, ask: BrowserLink.Ask, say: (String) -> Unit): String {
        try {
            if (life == 1) throw Stop("locked", LOCKED)
            if (life == 3 || life == 4) throw Stop("not-vault", VAULT)
            val g = BrowserLink.Fields(f.op, f.b, f.e, f.t, f.relays, f.name, f.site, ask.user ?: f.user)
            fun other(u: String): String? = if (u.isNotEmpty() && (ask.user == null || u != ask.user)) u else null
            val tooLong = Stop("error", "That login is too long to send to the browser.")
            return when (ask.what) {
                "user" -> {
                    val login = fill(ch, g, say, "The page asks for your username. The KEY shows ${f.site}. Press ENTER there.")
                    BrowserLink.gotBody(ask.i, "user", user = login.user) ?: throw Stop("no-login", "The KEY's login for ${f.site} has no username to send.")
                }
                "login" -> {
                    val login = fill(ch, g, say, "The page asks for your password. The KEY shows ${f.site}. Press ENTER there.")
                    BrowserLink.gotBody(ask.i, "login", user = other(login.user), password = login.password) ?: throw tooLong
                }
                "code" -> {
                    say("The page asks for a one-time code. The KEY shows the code for ${f.site}. Press ENTER there.")
                    val a = ch.otpRaw(f.site)
                    if (a.rsp != AppChannel.R_OTP) throw refusal(status(a), "The KEY refused.")
                    val code = try { AppChannel.parseOtp(a.body) } catch (e: BodyStatus) {
                        throw when (e.status) {
                            0x02 -> Stop("declined", "Cancelled on the KEY, or nobody pressed ENTER in time. Nothing was sent.")
                            0x03 -> Stop("no-login", "The KEY has no one-time code saved for ${f.site}.")
                            else -> refusal(e.status, "The KEY refused.")
                        }
                    } catch (e: BodyMalformed) { throw Stop("error", "The KEY's answer couldn't be read.") }
                    BrowserLink.gotBody(ask.i, "code", code = code) ?: throw Stop("error", "The KEY's code is not one this page can take.")
                }
                "new" -> {
                    val entry = logins(ch, f.site).firstOrNull { it.user.equals(g.user, ignoreCase = true) }
                    val site = entry?.site ?: Sites.family(f.site)
                    val new = makeAndSave(ch, entry, site, entry?.user ?: g.user, say,
                        if (entry == null) "The page asks for a new password. The KEY shows NEW ENTRY for $site. Hold ENTER there to save it."
                        else "The KEY already has this login, so it shows CHANGE ENTRY for $site. Hold ENTER there to save the new password.")
                    BrowserLink.gotBody(ask.i, "new", password = new) ?: throw Stop("error", "The new password could not be sent to the browser.")
                }
                "change" -> {
                    val login = fill(ch, g, say, "Step 1 of 2. The KEY shows ${f.site}. Press ENTER there to send the current password to the browser's form.")
                    val entry = logins(ch, f.site).firstOrNull { it.user.equals(login.user, ignoreCase = true) }
                        ?: throw Stop("no-login", "The KEY has no login for ${f.site} to change.")
                    val new = makeAndSave(ch, entry, entry.site, entry.user, say, "Step 2 of 2. The KEY shows CHANGE ENTRY for ${f.site}. Hold ENTER there to save the new password.")
                    BrowserLink.gotBody(ask.i, "change", user = other(login.user), password = new, current = login.password) ?: throw tooLong
                }
                else -> throw Stop("error", "The browser asked for something this app does not know.")
            }
        } catch (e: Stop) {
            // The session stays open: the browser can ask again, so no new QR is needed.
            throw Stop(e.reason, e.text.replace("then make a new QR in the browser.", "then ask again from the browser."))
        }
    }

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
