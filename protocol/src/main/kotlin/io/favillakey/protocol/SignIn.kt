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
    class Kept(private val lifeMs: Long = 60_000, private val now: () -> Long = { System.currentTimeMillis() }) {
        private val held = HashMap<String, Pair<Long, String>>()
        @Synchronized fun put(r: Request, message: String) { trim(); held[r.same] = now() to message }
        @Synchronized fun get(r: Request): String? { trim(); return held[r.same]?.second }
        private fun trim() { val t = now(); held.entries.removeAll { t - it.value.first >= lifeMs } }
    }

    // MARK: - A code the KEY scanned itself (KEY 11js, 1 Jan 2027)

    /** BUNKER_SCANNED, no body: the owner pointed the KEY's own camera at another app's code in Bluetooth
     *  mode and pressed ENTER there; the phone finishes it. Asked when a nudge has NUDGE_SCANNED set in its
     *  third byte, before the next 0x3C poll, and once after each connect in case the nudge was missed. */
    const val C_SCANNED = 0x62
    /** Encrypted: [state]; 0x01 then [n][name][client pubkey 32][bunker key 32][count 1 to 3] and [len][url] each. */
    const val R_SCANNED = 0xCA
    const val NUDGE_SCANNED = 0x08

    /** The app the KEY let in: its name as the code gave it, its client key, the bunker key the KEY made
     *  for it, and the relays the code named (where its answer goes and where it will ask from). */
    data class Scanned(val name: String, val client: String, val bunkerKey: String, val relays: List<String>)

    sealed class ScannedAnswer {
        /** 0x00: the KEY is not ready yet. Ask again in a second. */
        object NotReady : ScannedAnswer()
        /** 0x04: nothing for this install. */
        object None : ScannedAnswer()
        class Ready(val app: Scanned) : ScannedAnswer()
    }

    /** The decrypted 0xCA body, or null when it is not one. Relays that are not wss:// are refused. */
    fun parseScanned(b: ByteArray): ScannedAnswer? {
        if (b.isEmpty()) return null
        when (b.u8(0)) {
            0x00 -> return if (b.size == 1) ScannedAnswer.NotReady else null
            0x04 -> return if (b.size == 1) ScannedAnswer.None else null
            0x01 -> {}
            else -> return null
        }
        if (b.size < 2) return null
        val n = b.u8(1)
        var off = 2
        if (off + n + 65 > b.size) return null
        val name = String(b, off, n, Charsets.UTF_8).filter { it.code >= 0x20 && it.code != 0x7F }.trim().take(40); off += n
        val client = b.copyOfRange(off, off + 32).hex(); off += 32
        val bunkerKey = b.copyOfRange(off, off + 32).hex(); off += 32
        val count = b.u8(off); off += 1
        if (count < 1 || count > 3) return null
        val relays = ArrayList<String>()
        repeat(count) {
            if (off >= b.size) return null
            val len = b.u8(off); off += 1
            if (off + len > b.size) return null
            val url = String(b, off, len, Charsets.UTF_8).trim().trimEnd('/'); off += len
            if (!relayOk.matches(url)) return null
            if (url !in relays) relays.add(url)
        }
        return if (off == b.size) ScannedAnswer.Ready(Scanned(name, client, bunkerKey, relays)) else null
    }

    /** Ask BUNKER_SCANNED until the KEY has an answer (it says "not ready" while it pairs the app). Null:
     *  nothing for this install, or a KEY before 11js (it answers 0x07 and never sets the bit). */
    suspend fun scanned(caller: suspend (Int, ByteArray) -> AppChannel.Answer, tries: Int = 12, pollMs: Long = 1000): Scanned? {
        repeat(tries) {
            val a = caller(C_SCANNED, ByteArray(0))
            if (a.rsp == AppChannel.R_ERR) {
                val st = a.body.firstOrNull()?.toInt()?.and(0xFF) ?: 0xFF
                if (st == 0x07) return null
                throw KeyFailure(Bunker.refusal(st))
            }
            when (val p = if (a.rsp == R_SCANNED) parseScanned(a.body) else null) {
                is ScannedAnswer.Ready -> return p.app
                is ScannedAnswer.None -> return null
                is ScannedAnswer.NotReady -> delay(pollMs)
                null -> throw KeyFailure("The KEY's answer about the app it scanned couldn't be read.")
            }
        }
        return null
    }

    /** The answers a run is waiting for. Every poll of the KEY's outbox passes what it collected through
     *  `sift`, whoever polled. The first event from the app's bunker key to its client is the sign-in's
     *  answer (the app cannot ask anything before it has it): it is kept here for the run, which
     *  publishes it on the app's relays after listening there. After that only that same event is held
     *  back (the KEY puts it in the outbox again each time 0x62 says 0x01, for 5 minutes). Every other
     *  reply to the app goes on as usual: the iPhone's build 550 held all of them back, so the app's
     *  first request was never answered (the bench of 2 Jan 2027). */
    object Answers {
        private class Entry(val client: String, val bunkerKey: String, var answerId: String?, var early: String?, val at: Long)
        private val entries = ArrayList<Entry>()
        private fun prune() { val now = System.currentTimeMillis(); entries.removeAll { now - it.at > 420_000 } }
        private fun find(client: String, bunkerKey: String) = entries.firstOrNull { it.client == client && it.bunkerKey == bunkerKey }
        private fun idOf(m: String): String {
            val a = m.indexOf('{'); val b = m.lastIndexOf('}')
            return if (a < 0 || b <= a) "" else LinkEvent.fromJson(m.substring(a, b + 1))?.id ?: ""
        }

        @Synchronized fun expect(client: String, bunkerKey: String) {
            prune()
            if (find(client, bunkerKey) == null) entries.add(Entry(client, bunkerKey, null, null, System.currentTimeMillis()))
        }
        /** The answer another poll collected for this run, once. */
        @Synchronized fun take(client: String, bunkerKey: String): String? {
            val e = find(client, bunkerKey) ?: return null
            return e.early.also { e.early = null }
        }
        /** The run collected the answer with its own poll: later copies of it are held back. */
        @Synchronized fun got(answer: String, client: String, bunkerKey: String) {
            find(client, bunkerKey)?.let { if (it.answerId == null) it.answerId = idOf(answer) }
        }
        /** The run is over. With no answer seen, nothing is held back for it any more. */
        @Synchronized fun settle(client: String, bunkerKey: String) {
            val e = find(client, bunkerKey) ?: return
            e.early = null
            if (e.answerId == null) entries.remove(e)
        }
        /** What is left for the poll's own caller to publish. */
        @Synchronized fun sift(messages: List<String>): List<String> {
            prune()
            if (entries.isEmpty()) return messages
            return messages.filter { m ->
                val e = entries.firstOrNull { isAnswer(m, it.bunkerKey, it.client) } ?: return@filter true
                val id = idOf(m)
                val known = e.answerId
                if (known != null) return@filter id != known                  // only the answer itself is held back
                e.answerId = id; e.early = m
                false
            }
        }
        @Synchronized fun forgetAll() { entries.clear() }
    }

    /** The KEY's answer for a scanned app, collected with 0x3C. One poll that fails (a timeout, the KEY
     *  busy with another request) does not end it: it keeps asking for `ms` (the bench of 1 Jan 2027,
     *  where one failed poll told the owner to scan again). Anything else in the outbox goes to `stray`. */
    suspend fun collect(
        caller: suspend (Int, ByteArray) -> AppChannel.Answer, bunkerKey: String, client: String,
        ms: Long = 20_000, pauseMs: Long = 500, stray: (String) -> Unit = {},
    ): String? {
        val end = System.currentTimeMillis() + ms
        do {
            // Another poll may have collected it already (Answers.sift keeps it for this run).
            Answers.take(client, bunkerKey)?.let { return it }
            val replies = try {
                val p = caller(AppChannel.C_NIP46_POLL, ByteArray(0))
                if (p.rsp == AppChannel.R_NIP46) Bunker.decodeReplies(p.body) else null
            } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { null }
            var found: String? = null
            for (m in replies?.messages ?: emptyList()) { if (found == null && isAnswer(m, bunkerKey, client)) found = m else stray(m) }
            if (found != null) { Answers.got(found, client, bunkerKey); return found }
            delay(pauseMs)
        } while (System.currentTimeMillis() < end)
        return null
    }

    /** What the page says once the answer is sent (firmware issue #183, 1 Jan 2027): "Signed in" only
     *  when the other app has asked the KEY something. The same words in both apps. */
    object Words {
        /** How long the app is given to ask its first question. */
        const val PATIENCE_MS = 25_000L
        fun app(name: String) = name.ifEmpty { "the app" }
        fun waitingTitle(name: String) = "Waiting for " + app(name)
        fun waiting(name: String) = "Sent. Waiting for ${app(name)}. If it is on this phone, go back to it now."
        fun signedIn(name: String) = "${name.ifEmpty { "The app" }} is signed in. It has asked your KEY its first question."
        fun silent(name: String, byKey: Boolean) =
            "${name.ifEmpty { "The app" }} has not answered. Reload its page and " + if (byKey) "scan the new code with your KEY." else "scan the new code."
        fun notCollected(name: String) = "Your KEY scanned ${app(name)}'s code, but its answer could not be collected in 20 seconds. On the KEY, scan the code again."
        fun notTaken(name: String, device: String) =
            "Your KEY said yes to ${app(name)}, but none of the app's relays took the answer. Check this $device's internet, reload the app's page and scan the new code."
        /** A relay as the page and the log name it. */
        fun host(relay: String): String = relay.removePrefix("wss://").removePrefix("ws://").trimEnd('/')
        /** How long the KEY holds its answer: the phone sends it again for this long. */
        const val HOLDS_MS = 300_000L
        /** Between tries made without a tap. */
        const val RETRY_MS = 20_000L
        /** None of the app's relays took the answer (the iPhone bench of 2 Jan 2027: "Check this iPhone's
         *  internet" sent the owner the wrong way). The relay is named, and what to do in the app. */
        fun relaysFailed(name: String, relays: List<String>): String {
            val hosts = relays.map { host(it) }
            val who = if (hosts.size == 1) "${hosts[0]} did not answer." else if (hosts.isEmpty()) "The app named no relay."
                else "None of ${app(name)}'s relays answered (${hosts.joinToString(", ")})."
            return who + " In ${app(name)}, choose another Connection Relay and scan the new code."
        }
        const val KEEPS_TRYING = "Favilla keeps trying for 5 minutes, while your KEY holds the answer."
        const val TRY_AGAIN = "TRY AGAIN"
        fun stillFailed(name: String) = "Still no answer? A sign-in link does not use ${app(name)}'s relay: Favilla copies it and you paste it into the app's bunker box."
        const val LINK_INSTEAD = "USE A SIGN-IN LINK INSTEAD"
        fun linkCopied(name: String) = "Copied for 2 minutes. In ${app(name)}, choose to sign in with a bunker link and paste it."
        /** One line for the log: each relay by name and why it failed. */
        fun faultLine(faults: List<Pair<String, String>>) = faults.joinToString("; ") { "${host(it.first)}: ${it.second.ifEmpty { "no reason" }}" }
        /** KEY 11kk: a new app can sign and cannot read messages until the owner turns that on. */
        const val WHAT_IT_CAN_DO = "It will be able to ask your KEY to sign as you. It cannot read your messages unless you turn that on."
        fun turnedOn(device: String) = "Sign for other apps was off. Favilla has turned it on, so this $device can carry the app's requests to your KEY."
    }

    /** True when this reply is for an app that signed in with its own relays: it goes to every one of them. */
    fun forSignedInApp(message: String, lines: String): Boolean {
        val a = message.indexOf('{'); val b = message.lastIndexOf('}')
        if (a < 0 || b <= a || lines.isEmpty()) return false
        val ev = LinkEvent.fromJson(message.substring(a, b + 1)) ?: return false
        val clients = lines.split('\n').mapNotNull { l -> l.indexOf('|').takeIf { it == 64 }?.let { l.substring(0, 64) } }.toSet()
        return ev.tags.any { it.size >= 2 && it[0] == "p" && it[1].lowercase() in clients }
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
    fun withRelays(lines: String, r: Request): String = withRelays(lines, r.client, r.relays)
    fun withRelays(lines: String, client: String, relays: List<String>): String =
        (lines.split('\n').filter { it.length > 65 && !it.startsWith(client.lowercase() + "|") } + (client.lowercase() + "|" + relays.joinToString(","))).takeLast(16).joinToString("\n")
}
