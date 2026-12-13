// Bunker.kt - the bytes of the KEY's Bluetooth bunker (NIP-46 for other apps):
// the 0xB9 answer. The twin of decodeReplies in the iPhone app's
// Shared/Bunker.swift. The Android app does not run the bunker yet (PARITY.md);
// the decoder and its vectors are here so both apps read the same bytes.
package io.favillakey.protocol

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
    data class Nudge(val seq: Long, val waiting: Int, val vault: Int, val lock: Int?)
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
}
