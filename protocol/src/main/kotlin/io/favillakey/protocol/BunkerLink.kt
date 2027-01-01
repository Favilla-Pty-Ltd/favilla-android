// BunkerLink.kt - a bunker:// link for another Nostr app's sign-in box, made from the Autofill sheet
// (firmware issue #189, the owner's idea, 2 Jan 2027). = the iPhone app's Shared/BunkerLink.swift.
//
// The other app's page has a box that takes a bunker:// link. Favilla offers a row under it, the sheet
// asks the KEY for a new link (BUNKER_MINT 0x5C, one press of ENTER on the KEY, collected with 0x5D),
// and the link goes into the box. This is the link the owner makes by hand today: the same trust, made
// where it is needed. No firmware change (KEY 11jg and later).
//
// The firmware chat's rules, from the code (issue #189): NOSTR over Bluetooth, unlocked; BUNKER_INFO
// with bit 0 first in that life, or the link gets no bunker key of its own; 0x5C to 0x5D on one
// connection; and the phone must be listening for the new bunker key before the text goes into the box.
//
// The link holds the secret: it is never logged and never stored. Not run on a phone or against a KEY.
package io.favillakey.protocol

object BunkerLink {
    /** The name the KEY shows under NEW APP: printable ASCII, 1 to 23 bytes, with a letter or digit.
     *  A site's host is used as it is. With nothing usable the KEY shows "New app": the name is what the
     *  owner typed or what Android said, never a guess. */
    fun label(site: String): String {
        var s = site.trim()
        // An address is cut down to its host, lower case. A name is kept as it was typed.
        if (s.contains('.') && !s.contains(' ')) {
            s = s.lowercase()
            for (p in listOf("https://", "http://")) if (s.startsWith(p)) s = s.substring(p.length)
            val cut = s.indexOfFirst { it == '/' || it == '?' || it == '#' }
            if (cut >= 0) s = s.substring(0, cut)
            if (s.startsWith("www.")) s = s.substring(4)
        }
        val short = s.filter { it.code in 0x20..0x7E }.replace(Regex(" +"), " ").trim().take(23).trim()
        return if (short.any { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' }) short else "New app"
    }

    // ---- which relays go into the link

    /** How one relay answered the last time it was asked. ms null: it did not answer. at: unix seconds. */
    data class RelayCheck(val ms: Int?, val at: Long, val why: String = "")
    const val CHECK_AGE = 6 * 3600L

    /** The best three relays for a new link: those that answered, fastest first; then those never asked
     *  (or asked over six hours ago), in the KEY's order; then those that failed, so a link is never left
     *  with none. The phone listens on every one of the KEY's relays whatever this picks, so an app
     *  connected earlier is still heard on a slow relay it was given. */
    fun pick(relays: List<String>, checks: Map<String, RelayCheck>, now: Long = System.currentTimeMillis() / 1000, count: Int = 3): List<String> {
        val all = relays.filter { it.startsWith("wss://") }
        fun fresh(r: String) = checks[r]?.takeIf { now - it.at <= CHECK_AGE }
        val good = all.filter { fresh(it)?.ms != null }.sortedBy { fresh(it)?.ms ?: 0 }
        val unknown = all.filter { fresh(it) == null }
        val bad = all.filter { val c = fresh(it); c != null && c.ms == null }
        return (good + unknown + bad).take(count)
    }

    /** One line for the log: each relay by name and how it answered. */
    fun checkLine(found: Map<String, RelayCheck>): String = found.keys.sorted().joinToString("; ") { r ->
        val host = r.removePrefix("wss://")
        found[r]?.ms?.let { "$host $it ms" } ?: "$host failed (${found[r]?.why.orEmpty()})"
    }

    private fun hex(s: String, n: Int) = s.length == n && s.all { it in '0'..'9' || it in 'a'..'f' }

    /** bunker://<bunker key>?relay=<relay>&relay=<relay>&secret=<secret> (NIP-46). Relays are wss:// only;
     *  null with no relay, a key that is not 64 hex or a secret that is not 32 hex. */
    fun url(bunkerKey: String, relays: List<String>, secret: String): String? {
        val rs = relays.filter { it.startsWith("wss://") && it.length <= 120 }
        if (!hex(bunkerKey, 64) || !hex(secret, 32) || rs.isEmpty()) return null
        fun enc(s: String) = buildString {
            for (b in s.toByteArray(Charsets.UTF_8)) {
                val c = b.toInt().and(0xFF).toChar()
                if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in "-._~") append(c) else append("%%%02X".format(b.toInt() and 0xFF))
            }
        }
        return "bunker://" + bunkerKey + "?" + rs.take(6).joinToString("&") { "relay=" + enc(it) } + "&secret=" + secret
    }

    /** Does a text box say of itself that it takes a bunker link? `named` is what the page or app wrote:
     *  placeholder, hint, name, id, label. Never what was typed. */
    fun isBox(named: String): Boolean {
        val n = named.lowercase()
        return n.contains("bunker://") || Regex("(^|[^a-z])bunker([^a-z]|$)").containsMatchIn(n) || n.contains("nostrconnect") && n.contains("bunker")
    }

    fun refusal(st: Int): String = when (st) {
        0x04 -> Words.NOT_NOSTR
        0x05 -> Words.LOCKED
        0x06 -> "Your KEY is busy with another question, or one was just declined. Wait 15 seconds and try again."
        0x07 -> "Your KEY's firmware is too old to make a sign-in link from here. Update the KEY."
        0x0C -> "Your KEY already has 16 apps. On the KEY, remove one you no longer use, then try again."
        else -> Bunker.refusal(st)
    }

    class Made(val info: Bunker.Info, val bunkerKey: String, val secret: String)

    /** BUNKER_INFO first (its relays go into the link), then BUNKER_MINT and BUNKER_MINT_RESULT each
     *  second until the owner has answered on the KEY. All on one connection. */
    suspend fun mint(
        caller: suspend (Int, ByteArray) -> AppChannel.Answer, name: String,
        seconds: Int = 95, pollMs: Long = 1000, onAsking: (shown: Boolean) -> Unit = {},
    ): Made {
        fun st(a: AppChannel.Answer) = a.body.firstOrNull()?.toInt()?.and(0xFF) ?: 0xFF
        val i = caller(AppChannel.C_BUNKER_INFO, Bunker.infoWithKeys)
        if (i.rsp == AppChannel.R_ERR) throw KeyFailure(refusal(st(i)))
        val info = (if (i.rsp == AppChannel.R_BUNKER_INFO) Bunker.decodeInfo(i.body) else null)?.takeIf { it.relays.isNotEmpty() }
            ?: throw KeyFailure("Your KEY did not say which relays it uses. Open Favilla, then try again.")
        val a = caller(SignerMint.C_MINT, SignerMint.mintBody(name.toByteArray(Charsets.US_ASCII).copyOf(minOf(23, name.length))))
        if (!((a.rsp == AppChannel.R_ACK) && st(a) == 0x00)) throw KeyFailure(refusal(if (a.rsp == AppChannel.R_ACK || a.rsp == AppChannel.R_ERR) st(a) else 0xFF))
        val end = System.currentTimeMillis() + seconds * 1000L
        while (System.currentTimeMillis() < end) {
            kotlinx.coroutines.delay(pollMs)
            val r = caller(SignerMint.C_RESULT, ByteArray(0))
            if (r.rsp == AppChannel.R_ERR) throw KeyFailure(refusal(st(r)))
            when (val p = if (r.rsp == SignerMint.R_RESULT) SignerMint.parseResult(r.body) else null) {
                is SignerMint.Result.Asking -> onAsking(p.shown)
                is SignerMint.Result.Allowed -> return Made(info, p.bunkerKey, p.secret)
                is SignerMint.Result.Declined -> throw KeyFailure(Words.DECLINED)
                is SignerMint.Result.TimedOut -> throw KeyFailure(Words.TIMED_OUT)
                is SignerMint.Result.Nothing -> throw KeyFailure("Your KEY has no link waiting. Try again.")
                null -> throw KeyFailure("The KEY's answer couldn't be read.")
            }
        }
        throw KeyFailure(Words.TIMED_OUT)
    }

    /** The same words in both apps (tested). */
    object Words {
        const val ROW = "Sign-in link for a Nostr app"
        const val ROW_DETAIL = "A new bunker link from your KEY, for a box that asks for bunker://"
        const val TITLE = "Sign-in link"
        const val CONNECTING = "Connecting to your KEY"
        const val PRESS = "Press ENTER on your KEY"
        const val PRESS_MENU = "Go back to the KEY's home page, then press ENTER"
        const val LISTENING = "Getting ready to hear the app"
        const val KEY_SHOWS = "Your KEY shows NEW APP and this name. ENTER allows it, BACK declines."
        /** KEY 11kk: a new app can sign and cannot read messages until the owner turns that on. */
        const val WHAT_IT_IS = "It will be able to ask your KEY to sign as you. It cannot read your messages unless you turn that on."
        const val NOT_NOSTR = "Your KEY has to be in NOSTR over Bluetooth for this. On the KEY, switch to NOSTR, then try again."
        const val LOCKED = "Your KEY is locked. Enter the NOSTR PIN on the KEY, then try again."
        const val DECLINED = "Declined on the KEY. Nothing was made."
        const val TIMED_OUT = "Nobody pressed ENTER on the KEY in time. Nothing was made."
        const val TURN_ON = "Sign for other apps is off. Open Favilla > Settings > Sign for other apps and turn it on, then try again."
        const val OPEN_FIRST = "Open Favilla, then press Continue"
        fun openFirstWhy(device: String) =
            "The link is made, but Favilla could not confirm that this $device will be woken when the app connects. Fill the link, open Favilla, then go back and press Continue."
        const val FILL = "FILL THE LINK"
        const val COPY = "COPY THE LINK"
        const val COPY_WHY = "For a box Favilla's row does not show under. The link is copied for 2 minutes and is not kept. Paste it into the app's bunker box."
        const val MAKE = "MAKE A SIGN-IN LINK"
        const val NAME_ASK = "What is the app called? Your KEY shows this name when it asks."
    }
}
