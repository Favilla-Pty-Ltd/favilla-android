// Bytes.kt - small helpers for byte strings.
package io.favillakey.protocol

import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

fun bytesOf(vararg v: Int): ByteArray = ByteArray(v.size) { v[it].toByte() }
fun ByteArray.u8(i: Int): Int = this[i].toInt() and 0xFF
fun ByteArray.hex(): String = joinToString("") { "%02x".format(it.toInt() and 0xFF) }
fun String.unhex(): ByteArray {
    val s = filter { !it.isWhitespace() }
    require(s.length % 2 == 0) { "odd hex" }
    return ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}

/** H(k, x) = HMAC-SHA256. */
fun hmac(key: ByteArray, msg: ByteArray): ByteArray {
    val m = Mac.getInstance("HmacSHA256")
    m.init(SecretKeySpec(key, "HmacSHA256"))
    return m.doFinal(msg)
}

fun le32(v: Long): ByteArray = bytesOf((v and 0xFF).toInt(), ((v shr 8) and 0xFF).toInt(), ((v shr 16) and 0xFF).toInt(), ((v shr 24) and 0xFF).toInt())
fun be64(v: Long): ByteArray = ByteArray(8) { ((v shr (56 - 8 * it)) and 0xFF).toByte() }

fun constantTimeEqual(a: ByteArray, b: ByteArray): Boolean {
    if (a.size != b.size) return false
    var d = 0
    for (i in a.indices) d = d or (a[i].toInt() xor b[i].toInt())
    return d == 0
}

/** Reads fields off a body; throws BodyMalformed past the end. */
class Reader(private val b: ByteArray, var pos: Int = 0) {
    fun byte(): Int = take(1).u8(0)
    fun take(n: Int): ByteArray {
        if (n < 0 || pos + n > b.size) throw BodyMalformed()
        val out = b.copyOfRange(pos, pos + n)
        pos += n
        return out
    }
    fun text(): String = String(take(byte()), Charsets.UTF_8)
    fun u16le(): Int { val t = take(2); return t.u8(0) or (t.u8(1) shl 8) }
    fun u32le(): Long { val t = take(4); return t.u8(0).toLong() or (t.u8(1).toLong() shl 8) or (t.u8(2).toLong() shl 16) or (t.u8(3).toLong() shl 24) }
    val atEnd: Boolean get() = pos == b.size
}

/** A status byte where the asked-for thing should be. */
class BodyStatus(val status: Int) : Exception("status 0x%02X".format(status))
class BodyMalformed : Exception("malformed body")
