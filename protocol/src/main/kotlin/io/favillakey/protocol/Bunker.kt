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
}
