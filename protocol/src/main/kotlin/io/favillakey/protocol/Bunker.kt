// Bunker.kt - the bytes of the KEY's Bluetooth bunker (NIP-46 for other apps):
// the 0xB9 answer. The twin of decodeReplies in the iPhone app's
// Shared/Bunker.swift. The Android app does not run the bunker yet (PARITY.md);
// the decoder and its vectors are here so both apps read the same bytes.
package io.favillakey.protocol

import kotlinx.coroutines.delay

object Bunker {
    /** A request the KEY took and dropped without a reply (KEY 11gj). id: the first 8 bytes of the request event's id. */
    data class Drop(val id: String, val reason: Int) {
        val text: String get() = when (reason) {
            1 -> "unpaired"
            2 -> "unauthorised"
            3 -> "duplicate"
            4 -> "stale"
            5 -> "throttled"
            6 -> "bad"
            7 -> "low memory: send it again later"
            else -> "reason $reason"
        }
    }

    /** messages: relay messages (["EVENT",{...}]) ready to publish. */
    data class Replies(val more: Boolean, val messages: List<String>, val drops: List<Drop> = emptyList())

    /** [flags][count] then [len u16 LE][message] per reply; with flags bit1, [n] then [id 8][reason 1] per drop.
     *  null: not a whole answer (a short or zero-length reply, a short drops list, bytes left over). */
    fun decodeReplies(b: ByteArray): Replies? {
        if (b.size < 2) return null
        val flags = b[0].toInt() and 0xFF
        var off = 2
        val out = ArrayList<String>()
        repeat(b[1].toInt() and 0xFF) {
            if (off + 2 > b.size) return null
            val n = (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)
            off += 2
            if (n == 0 || off + n > b.size) return null
            out.add(String(b, off, n, Charsets.UTF_8))
            off += n
        }
        val drops = ArrayList<Drop>()
        if (flags and 2 != 0) {
            if (off >= b.size) return null
            val n = b[off].toInt() and 0xFF
            off += 1
            if (off + 9 * n > b.size) return null
            repeat(n) {
                drops.add(Drop(b.copyOfRange(off, off + 8).hex(), b[off + 8].toInt() and 0xFF))
                off += 9
            }
        }
        if (off != b.size) return null
        return Replies(flags and 1 != 0, out, drops)
    }

    // ---- the KEY's Bluetooth wake nudge (11i), and BUNKER_INFO

    const val nudgeSeconds = 3
    const val lockUnlocked = 0x01
    const val lockChanged = 0x02
    /** BUNKER_INFO request body: bit 0 asks the KEY to list the bunker keys (11hf). */
    val infoWithKeys = byteArrayOf(0x01)

    /** The bunker's identity: the Nostr pubkey, its relays, and (11hf) the
     *  per-link bunker keys. `all` is every pubkey to listen for. */
    data class Info(val pubkey: String, val relays: List<String>, val keys: List<String>? = null) {
        val all: List<String> get() = listOf(pubkey) + (keys ?: emptyList()).filter { it != pubkey }
    }

    /** R_NUDGE: [seq u32 LE][replies waiting 1] then, newer KEYs, [vault 1][lock 1].
     *  lock null on an older KEY. */
    data class Nudge(val seq: Long, val waiting: Int, val vault: Int, val lock: Int?) {
        /** 11js: the KEY scanned another app's sign-in code; ask BUNKER_SCANNED before the next poll. */
        val scanned: Boolean get() = vault and SignIn.NUDGE_SCANNED != 0
    }
    fun decodeNudge(b: ByteArray): Nudge? {
        if (b.size < 5) return null
        val seq = (b[0].toLong() and 0xFF) or ((b[1].toLong() and 0xFF) shl 8) or ((b[2].toLong() and 0xFF) shl 16) or ((b[3].toLong() and 0xFF) shl 24)
        return Nudge(seq, b[4].toInt() and 0xFF, if (b.size >= 6) b[5].toInt() and 0xFF else 0, if (b.size >= 7) b[6].toInt() and 0xFF else null)
    }

    private val relayOk = Regex("^[A-Za-z0-9.-]+(:[0-9]{1,5})?(/[A-Za-z0-9._~/-]*)?$")
    /** BUNKER_INFO (0xBA): [pubkey 32][relay count][len][host]... then, with the
     *  bit-0 ask, [key count][pubkey 32].... null: not a whole answer. */
    fun decodeInfo(b: ByteArray): Info? {
        if (b.size < 33) return null
        val pk = b.copyOfRange(0, 32).hex()
        var off = 33
        val relays = ArrayList<String>()
        repeat(b[32].toInt() and 0xFF) {
            if (off >= b.size) return null
            val n = b[off].toInt() and 0xFF; off += 1
            if (n == 0 || off + n > b.size) return null
            val h = String(b, off, n, Charsets.UTF_8)
            if (!relayOk.matches(h)) return null
            relays.add("wss://$h"); off += n
        }
        if (relays.isEmpty()) return null
        if (off == b.size) return Info(pk, relays)
        val n = b[off].toInt() and 0xFF; off += 1
        if (off + n * 32 != b.size) return null
        val keys = (0 until n).map { b.copyOfRange(off + it * 32, off + (it + 1) * 32).hex() }
        return Info(pk, relays, keys)
    }

    /** The KEY's refusal of a bunker command (R_ERR body[0]). */
    fun refusal(st: Int): String = when (st) {
        0x04 -> "Your KEY isn't in Bluetooth mode. On the KEY: Settings > Network > Change mode > Bluetooth."
        0x05 -> "Your KEY is locked. Enter the NOSTR PIN on the KEY."
        0x06 -> "An approval is on the KEY's screen, or it has 8 requests waiting. Trying again shortly."
        0x07 -> "The KEY couldn't read that request."
        else -> AppChannel.statusText(st)
    }

    /** kind of a relay message ["EVENT",sub,{...}] or ["EVENT",{...}], or null. */
    fun kindOf(message: String): Int? {
        val i = message.indexOf("\"kind\"")
        if (i < 0) return null
        var j = i + 6
        while (j < message.length && (message[j] == ':' || message[j] == ' ')) j++
        var num = ""
        while (j < message.length && message[j].isDigit()) { num += message[j]; j++ }
        return num.toIntOrNull()
    }

    // ---- Serving requests through the KEY (the twin of iPhone Bunker.serve)

    const val S_BUSY = 0x06
    const val S_BAD_REQUEST = 0x07
    const val R_NIP46 = AppChannel.R_NIP46

    class Outcome {
        var taken = 0; var sent = 0; var replies = 0; var waiting = false; var error: String? = null
        var later: List<Pair<String, ByteArray>> = emptyList()
    }

    /** decodeReplies, or a message when the KEY's answer can't be used. */
    private fun repliesOf(a: AppChannel.Answer): Pair<Replies?, String?> {
        if (a.rsp == R_NIP46) { val r = decodeReplies(a.body); return if (r != null) r to null else null to "The KEY's answer couldn't be read (type b9, ${a.body.size} bytes). Its replies were not published." }
        if (a.rsp == AppChannel.R_ERR) return null to refusal(a.body.firstOrNull()?.toInt()?.and(0xFF) ?: 0xFF)
        return null to "The KEY answered type %02x (needs the bunker drop).".format(a.rsp)
    }

    /** Hand each request to the KEY, publish its replies, and poll while the KEY
     *  says more is coming, until [deadlineMs] (System.currentTimeMillis). The
     *  KEY call and the relay publish are injected so this is tested on Linux. */
    suspend fun serve(
        reqs: List<Pair<String, ByteArray>>,
        caller: suspend (Int, ByteArray) -> AppChannel.Answer,
        publish: suspend (List<String>) -> Int,
        deadlineMs: Long,
        poll: Boolean = false,
        seen: (List<String>) -> Unit = {},
        log: (String) -> Unit = {},
    ): Outcome {
        val o = Outcome()
        var more = poll
        fun left() = deadlineMs - System.currentTimeMillis()
        suspend fun take(a: AppChannel.Answer): Boolean {
            val (r, err) = repliesOf(a)
            if (r == null) { o.error = err; return false }
            more = r.more
            o.replies += r.messages.size
            for (d in r.drops) log("request ${d.id.take(16)} dropped by the KEY: ${d.text}")
            if (r.messages.isNotEmpty()) {
                val n = publish(r.messages)
                o.sent += n
                log("published ${r.messages.size} repl${if (r.messages.size == 1) "y" else "ies"}, $n accepted")
            }
            return true
        }
        var pending = reqs
        while (true) {
            o.later = emptyList()
            loop@ for (i in pending.indices) {
                val (id, ev) = pending[i]
                if (ev.size > 32_768) { log("request ${id.take(16)} too large, skipped"); seen(listOf(id)); continue }
                val a = try { caller(AppChannel.C_NIP46, ev) } catch (e: Exception) { o.error = e.message ?: "error"; break@loop }
                val st = if (a.rsp == AppChannel.R_ERR) a.body.firstOrNull()?.toInt()?.and(0xFF) else null
                if (st == S_BUSY) { o.later = pending.subList(i, pending.size).toList(); more = true; log("KEY busy: ${o.later.size} wait"); break@loop }
                if (st == S_BAD_REQUEST) { seen(listOf(id)); log("request ${id.take(16)} refused as unreadable"); continue }
                if (!take(a)) break@loop
                seen(listOf(id)); o.taken++
                log("request ${id.take(16)} taken by the KEY")
            }
            while (more && o.error == null && left() > 600) {
                delay(250)
                val a = try { caller(AppChannel.C_NIP46_POLL, ByteArray(0)) } catch (e: Exception) { o.error = e.message ?: "error"; break }
                if (!take(a)) break
            }
            if (o.later.isEmpty() || more || o.error != null || left() <= 2000) break
            pending = o.later
        }
        o.waiting = more && o.error == null
        return o
    }
}
