// Cbor.kt - the small part of CBOR (RFC 8949) that CTAP2 uses.
//
// Encoding is CTAP2 canonical: shortest lengths, definite lengths only, map
// keys sorted by their encoded bytes (shorter first, then byte order).
// The twin of the iPhone app's Shared/CBOR.swift.
package io.favillakey.protocol

sealed class Cbor {
    class UInt(val v: Long) : Cbor()           // 0 .. 2^63-1 (CTAP2 never needs more)
    class Negative(val v: Long) : Cbor()       // the value itself, always < 0
    class Bytes(val v: ByteArray) : Cbor()
    class Text(val v: String) : Cbor()
    class Array(val v: List<Cbor>) : Cbor()
    class Map(val v: List<Pair<Cbor, Cbor>>) : Cbor()
    class Bool(val v: Boolean) : Cbor()
    object Null : Cbor()

    override fun equals(other: Any?) = other is Cbor && encoded().contentEquals(other.encoded())
    override fun hashCode() = encoded().contentHashCode()

    operator fun get(key: Int): Cbor? = lookup(int(key.toLong()))
    operator fun get(key: String): Cbor? = lookup(Text(key))
    private fun lookup(k: Cbor): Cbor? {
        val m = this as? Map ?: return null
        val want = k.encoded()
        return m.v.firstOrNull { it.first.encoded().contentEquals(want) }?.second
    }

    val data: ByteArray? get() = (this as? Bytes)?.v
    val string: String? get() = (this as? Text)?.v
    val long: Long? get() = when (this) { is UInt -> v; is Negative -> v; else -> null }

    fun encoded(): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        encode(out)
        return out.toByteArray()
    }

    private fun encode(out: java.io.ByteArrayOutputStream) {
        when (this) {
            is UInt -> head(0, v, out)
            is Negative -> head(1, -1 - v, out)
            is Bytes -> { head(2, v.size.toLong(), out); out.write(v) }
            is Text -> { val u = v.toByteArray(Charsets.UTF_8); head(3, u.size.toLong(), out); out.write(u) }
            is Array -> { head(4, v.size.toLong(), out); v.forEach { it.encode(out) } }
            is Map -> {
                val enc = v.map { it.first.encoded() to it.second.encoded() }.sortedWith { a, b ->
                    if (a.first.size != b.first.size) a.first.size - b.first.size else compareBytes(a.first, b.first)
                }
                head(5, enc.size.toLong(), out)
                for ((k, x) in enc) { out.write(k); out.write(x) }
            }
            is Bool -> out.write(if (v) 0xF5 else 0xF4)
            is Null -> out.write(0xF6)
        }
    }

    class DecodeError(why: String) : Exception(why)

    companion object {
        fun int(v: Long): Cbor = if (v >= 0) UInt(v) else Negative(v)
        fun int(v: Int): Cbor = int(v.toLong())
        fun map(vararg p: Pair<Cbor, Cbor>): Cbor = Map(p.toList())

        private fun compareBytes(a: ByteArray, b: ByteArray): Int {
            for (i in 0 until minOf(a.size, b.size)) {
                val d = (a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF)
                if (d != 0) return d
            }
            return a.size - b.size
        }

        private fun head(major: Int, n: Long, out: java.io.ByteArrayOutputStream) {
            val m = major shl 5
            when {
                n < 24 -> out.write(m or n.toInt())
                n <= 0xFF -> { out.write(m or 24); out.write(n.toInt()) }
                n <= 0xFFFF -> { out.write(m or 25); out.write((n shr 8).toInt()); out.write((n and 0xFF).toInt()) }
                n <= 0xFFFF_FFFFL -> { out.write(m or 26); for (s in 24 downTo 0 step 8) out.write(((n shr s) and 0xFF).toInt()) }
                else -> { out.write(m or 27); for (s in 56 downTo 0 step 8) out.write(((n shr s) and 0xFF).toInt()) }
            }
        }

        /** Decode exactly one item that fills `data`. */
        fun decode(data: ByteArray): Cbor {
            val r = Rd(data)
            val v = r.item(0)
            if (r.pos != data.size) throw DecodeError("trailing")
            return v
        }

        /** Decode the first item in `data` from `offset`; returns it and where it ended. */
        fun decodeFirst(data: ByteArray, offset: Int = 0): Pair<Cbor, Int> {
            val r = Rd(data)
            r.pos = offset
            val v = r.item(0)
            return v to r.pos
        }
    }

    private class Rd(val b: ByteArray) {
        var pos = 0
        fun byte(): Int { if (pos >= b.size) throw DecodeError("truncated"); return b[pos++].toInt() and 0xFF }
        fun take(n: Long): ByteArray {
            if (n < 0 || pos + n > b.size) throw DecodeError("truncated")
            val out = b.copyOfRange(pos, pos + n.toInt())
            pos += n.toInt()
            return out
        }
        fun arg(info: Int): Long = when (info) {
            in 0..23 -> info.toLong()
            24 -> byte().toLong()
            25, 26, 27 -> {
                val n = if (info == 25) 2 else if (info == 26) 4 else 8
                var v = 0L
                for (x in take(n.toLong())) {
                    if (v ushr 55 != 0L) throw DecodeError("too large")   // would not fit a signed 64-bit value
                    v = (v shl 8) or (x.toLong() and 0xFF)
                }
                v
            }
            else -> throw DecodeError("unsupported")   // indefinite lengths: CTAP2 never sends them
        }
        fun item(depth: Int): Cbor {
            if (depth >= 16) throw DecodeError("too deep")
            val ib = byte()
            val major = ib shr 5
            val info = ib and 0x1F
            return when (major) {
                0 -> UInt(arg(info))
                1 -> Negative(-1 - arg(info))
                2 -> Bytes(take(arg(info)))
                3 -> Text(String(take(arg(info)), Charsets.UTF_8))
                4 -> {
                    val n = arg(info)
                    if (n > b.size) throw DecodeError("truncated")
                    Array((0 until n.toInt()).map { item(depth + 1) })
                }
                5 -> {
                    val n = arg(info)
                    if (n > b.size) throw DecodeError("truncated")
                    Map((0 until n.toInt()).map { val k = item(depth + 1); k to item(depth + 1) })
                }
                7 -> when (info) {
                    20 -> Bool(false)
                    21 -> Bool(true)
                    22 -> Null
                    else -> throw DecodeError("unsupported")
                }
                else -> throw DecodeError("unsupported")   // tags (6) are not used in CTAP2
            }
        }
    }
}
