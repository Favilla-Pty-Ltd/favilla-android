// SignIn.kt - "Sign in with Favilla" (firmware issue #183, KEY 11jh): another
// Nostr app shows a nostrconnect:// request (NIP-46), as a link that opens
// Favilla or as a QR code Favilla scans. The owner says ALLOW on the phone and
// presses ENTER on the KEY; the KEY makes the answer and the phone carries it
// to the relays the request named. The twin of the iPhone app's
// Shared/SignIn.swift, held to the same vectors (sign_in_vectors.json).
//
// The request holds the secret: it is never logged and never stored. Any web
// page can open the link, so nothing is relaxed for it and nothing is asked of
// the KEY before the owner's ALLOW.
package io.favillakey.protocol

import kotlinx.coroutines.delay

object SignIn {
    const val C_ACCEPT = 0x5F          // encrypted body: [n][name][client pubkey 32][s][secret] -> 0xB1 [status]
    const val WEB_PREFIX = "https://favillakey.io/connect/#"
    const val SCHEME = "nostrconnect://"
    const val OLD_FIRMWARE = "This KEY's firmware cannot do Sign in with Favilla yet. It needs KEY 11jh or later."
    const val MAX_RELAYS = 4

    /** What a request asks, read and checked. name: as the app calls itself, for the phone's page. */
    data class Request(val client: String, val relays: List<String>, val secret: String, val name: String, val callback: String?) {
        /** The name the KEY shows (BUNKER_MINT's rules). */
        val label: ByteArray get() = SignerMint.label(name, "app")
        /** What tells one request from another: the same one opened again within a minute gets the same answer. */
        val same: String get() = "$client|$secret"
    }

    private fun percentDecode(s: String): String? {
        val out = java.io.ByteArrayOutputStream()
        var i = 0
        val b = s.toByteArray(Charsets.UTF_8)
        while (i < b.size) {
            if (b[i] == '%'.code.toByte()) {
                if (i + 2 >= b.size) return null
                val h = hexDigit(b[i + 1].toInt()); val l = hexDigit(b[i + 2].toInt())
                if (h < 0 || l < 0) return null
                out.write(h * 16 + l); i += 3
            } else { out.write(b[i].toInt()); i++ }
        }
        val bytes = out.toByteArray()
        val text = String(bytes, Charsets.UTF_8)
        return if (text.toByteArray(Charsets.UTF_8).contentEquals(bytes)) text else null      // not valid UTF-8
    }
    private fun hexDigit(c: Int): Int = when (c) { in '0'.code..'9'.code -> c - '0'.code; in 'a'.code..'f'.code -> c - 'a'.code + 10; in 'A'.code..'F'.code -> c - 'A'.code + 10; else -> -1 }

    private val relayOk = Regex("^wss://[A-Za-z0-9.-]{1,80}(:[0-9]{1,5})?(/[A-Za-z0-9._~/-]{0,60})?$")
    private val schemeOk = Regex("^[a-z][a-z0-9+.-]{1,40}$")
    /** Schemes a callback may never have: a page's own, a file's, or one the phone itself acts on. */
    private val schemeNo = setOf("http", "javascript", "data", "file", "content", "intent", "about", "blob", "vbscript", "tel", "sms", "mailto", "market", "android-app", "ws", "wss", "ftp", "nostrconnect", "bunker", "nostrsigner")

    /** A callback is https or an app's own scheme, and nothing else. Null: there is none to open. */
    fun callback(raw: String?): String? {
        val s = raw?.trim() ?: return null
        if (s.isEmpty() || s.length > 512 || s.any { it.code < 0x21 || it.code > 0x7E }) return null
        val colon = s.indexOf(':')
        if (colon < 1) return null
        val scheme = s.substring(0, colon).lowercase()
        if (scheme == "https") return if (s.length > 8 && s.substring(5, 8) == "://" && s[8] != '/') s else null
        return if (schemeOk.matches(scheme) && scheme !in schemeNo) s else null
    }

    /** A scanned code or an opened link as a request, or null. Takes "nostrconnect://..." and
     *  "https://favillakey.io/connect/#" followed by that, percent-encoded; both exactly as written. */
    fun parse(text: String): Request? {
        var t = text.trim()
        if (t.length > 4096) return null
        if (t.startsWith(WEB_PREFIX)) t = percentDecode(t.substring(WEB_PREFIX.length)) ?: return null
        if (!t.startsWith(SCHEME)) return null
        val rest = t.substring(SCHEME.length)
        val q = rest.indexOf('?')
        if (q != 64) return null
        val client = rest.substring(0, 64)
        if (!client.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return null
        val relays = ArrayList<String>()
        var secret: String? = null; var name = ""; var cb: String? = null
        for (part in rest.substring(65).split('&')) {
            val eq = part.indexOf('=')
            if (eq < 1) continue
            val v = percentDecode(part.substring(eq + 1)) ?: return null
            when (part.substring(0, eq)) {
                "relay" -> { val r = v.trim().trimEnd('/'); if (relayOk.matches(r) && r !in relays && relays.size < MAX_RELAYS) relays.add(r) }
                "secret" -> { if (secret != null) return null; secret = v }
                "name" -> if (name.isEmpty()) name = v.filter { it.code >= 0x20 && it.code != 0x7F }.trim().take(40)
                "callback" -> if (cb == null) cb = v
            }
        }
        val s = secret ?: return null
        if (s.isEmpty() || s.length > 64 || s.any { it.code < 0x21 || it.code > 0x7E }) return null
        if (relays.isEmpty()) return null
        return Request(client.lowercase(), relays, s, name, callback(cb))
    }

    /** BUNKER_ACCEPT's body (it crosses encrypted). */
    fun acceptBody(r: Request): ByteArray {
        val label = r.label
        val s = r.secret.toByteArray(Charsets.US_ASCII)
        return byteArrayOf(label.size.toByte()) + label + r.client.unhex() + byteArrayOf(s.size.toByte()) + s
    }

    /** The KEY's answer to the other app: a relay message holding a kind 24133 event from the new
     *  bunker key, tagged to the request's client. Anything else among the replies is not it. */
    fun isAnswer(message: String, bunkerKey: String, client: String): Boolean {
        val a = message.indexOf('{'); val b = message.lastIndexOf('}')
        if (a < 0 || b <= a) return false
        val ev = LinkEvent.fromJson(message.substring(a, b + 1)) ?: return false
        return ev.kind == 24133 && ev.pubkey == bunkerKey.lowercase() && ev.tags.any { it.size >= 2 && it[0] == "p" && it[1].lowercase() == client.lowercase() }
    }

    /** BUNKER_ACCEPT, then BUNKER_MINT_RESULT about once a second until the owner has answered on
     *  the KEY, then the 0x3C poll that holds the answer event. Returns the new bunker key and the
     *  relay message to publish on the request's relays. Replies that are not the answer go to `stray`. */
    suspend fun accept(
        caller: suspend (Int, ByteArray) -> AppChannel.Answer,
        r: Request,
        onAsking: (shown: Boolean) -> Unit = {},
        stray: (String) -> Unit = {},
        pollMs: Long = 1000,
    ): Pair<String, String> {
        val a = caller(C_ACCEPT, acceptBody(r))
        val st = a.body.firstOrNull()?.toInt()?.and(0xFF) ?: 0xFF
        if (a.rsp == AppChannel.R_ERR) throw KeyFailure(if (st == 0x07) OLD_FIRMWARE else Bunker.refusal(st))
        if (a.rsp != AppChannel.R_ACK) throw KeyFailure(OLD_FIRMWARE)
        if (st != 0x00) throw KeyFailure(if (st == 0x07) OLD_FIRMWARE else SignerMint.mintText(st))
        onAsking(true)
        var key: String? = null
        for (i in 0 until 110) {
            delay(pollMs)
            val res = caller(SignerMint.C_RESULT, ByteArray(0))
            if (res.rsp == AppChannel.R_ERR) throw KeyFailure(Bunker.refusal(res.body.firstOrNull()?.toInt()?.and(0xFF) ?: 0xFF))
            when (val p = if (res.rsp == SignerMint.R_RESULT) SignerMint.parseResult(res.body) else null) {
                is SignerMint.Result.Asking -> onAsking(p.shown)
                is SignerMint.Result.Allowed -> key = p.bunkerKey
                is SignerMint.Result.Declined -> throw KeyFailure("Not signed in: DECLINE was pressed on the KEY, or the KEY locked.")
                is SignerMint.Result.TimedOut -> throw KeyFailure("Not signed in: nobody pressed ENTER on the KEY in time.")
                is SignerMint.Result.Nothing -> throw KeyFailure("The KEY has no answer waiting. Try again.")
                null -> throw KeyFailure("The KEY's answer couldn't be read. Try again.")
            }
            if (key != null) break
        }
        val bunkerKey = key ?: throw KeyFailure("Not signed in: nobody pressed ENTER on the KEY in time.")
        repeat(20) {
            val p = caller(AppChannel.C_NIP46_POLL, ByteArray(0))
            if (p.rsp == AppChannel.R_ERR) throw KeyFailure(Bunker.refusal(p.body.firstOrNull()?.toInt()?.and(0xFF) ?: 0xFF))
            val replies = (if (p.rsp == AppChannel.R_NIP46) Bunker.decodeReplies(p.body) else null) ?: throw KeyFailure("The KEY's answer couldn't be read.")
            var found: String? = null
            for (m in replies.messages) if (found == null && isAnswer(m, bunkerKey, r.client)) found = m else stray(m)
            if (found != null) return bunkerKey to found
            delay(minOf(pollMs, 500))
        }
        throw KeyFailure("You pressed ENTER, but the KEY did not hand over its answer. Open the request again within a minute.")
    }

    /** The answers of the last minute, by request: the same request opened again (the other app was
     *  asleep) gets the same event again and the KEY is not asked. In memory only. */
    class Kept(private val now: () -> Long = { System.currentTimeMillis() }) {
        private val held = HashMap<String, Pair<Long, String>>()
        @Synchronized fun put(r: Request, message: String) { trim(); held[r.same] = now() to message }
        @Synchronized fun get(r: Request): String? { trim(); return held[r.same]?.second }
        private fun trim() { val t = now(); held.entries.removeAll { t - it.value.first >= 60_000 } }
    }

    /** The relays to listen on for apps signed in this way, beside the KEY's own: "client|relay,relay"
     *  lines. Kept while the app is paired; dropped when the phone's pairing is forgotten. */
    fun relaysLine(r: Request): String = r.client + "|" + r.relays.joinToString(",")
    fun extraRelays(lines: String, own: List<String>): List<String> {
        val out = ArrayList<String>()
        for (l in lines.split('\n')) {
            val bar = l.indexOf('|')
            if (bar != 64) continue
            for (u in l.substring(65).split(',')) if (relayOk.matches(u) && u !in own && u !in out) out.add(u)
        }
        return out.take(8)
    }
    /** The stored lines with this request's added: one line a client, the newest 16 kept. */
    fun withRelays(lines: String, r: Request): String =
        (lines.split('\n').filter { it.length > 65 && !it.startsWith(r.client + "|") } + relaysLine(r)).takeLast(16).joinToString("\n")
}
