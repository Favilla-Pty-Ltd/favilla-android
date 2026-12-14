// BtcEC.kt - the public half of Bitcoin's curve: reading public keys, adding a
// tweak (BIP-32 public derivation) and checking a signature. The Kotlin twin of
// BitcoinCore's Secp256k1.swift, ported one to one. The wallet holds no private
// key, so nothing here needs to be constant time. Pure Kotlin, tested on Linux.
package io.favillakey.protocol

/** A 256-bit number, four 64-bit limbs, least significant first. */
class U256(val l: ULongArray) {
    constructor(v: ULong) : this(ulongArrayOf(v, 0u, 0u, 0u))
    val isZero: Boolean get() = (l[0] or l[1] or l[2] or l[3]) == 0uL
    val isOdd: Boolean get() = (l[0] and 1uL) == 1uL
    fun bit(i: Int): Boolean = ((l[i / 64] shr (i % 64)) and 1uL) == 1uL
    val be: ByteArray get() {
        val out = ByteArray(32); var k = 0
        for (i in 3 downTo 0) { var s = 56; while (s >= 0) { out[k++] = ((l[i] shr s) and 0xFFuL).toByte(); s -= 8 } }
        return out
    }
    override fun equals(other: Any?): Boolean = other is U256 && l.contentEquals(other.l)
    override fun hashCode(): Int = l.contentHashCode()

    companion object {
        val zero = U256(ulongArrayOf(0u, 0u, 0u, 0u))
        val one = U256(1u)
        fun be(d: ByteArray): U256? {
            if (d.size != 32) return null
            val l = ULongArray(4) { i -> (0 until 8).fold(0uL) { a, j -> (a shl 8) or (d[(3 - i) * 8 + j].toULong() and 0xFFuL) } }
            return U256(l)
        }
        fun less(a: U256, b: U256): Boolean {
            for (i in 3 downTo 0) if (a.l[i] != b.l[i]) return a.l[i] < b.l[i]
            return false
        }
        /** (hi, lo) of a 64x64 multiply, via 32-bit halves. */
        fun mul64(a: ULong, b: ULong): Pair<ULong, ULong> {
            val aL = a and 0xFFFFFFFFuL; val aH = a shr 32
            val bL = b and 0xFFFFFFFFuL; val bH = b shr 32
            val ll = aL * bL; val lh = aL * bH; val hl = aH * bL; val hh = aH * bH
            val mid = (ll shr 32) + (lh and 0xFFFFFFFFuL) + (hl and 0xFFFFFFFFuL)
            val lo = (ll and 0xFFFFFFFFuL) or (mid shl 32)
            val hi = hh + (lh shr 32) + (hl shr 32) + (mid shr 32)
            return hi to lo
        }
        fun addc(a: U256, b: U256): Pair<U256, Boolean> {
            val r = ULongArray(4); var c = false
            for (i in 0 until 4) {
                val s1 = a.l[i] + b.l[i]; val o1 = s1 < a.l[i]
                val ci = if (c) 1uL else 0uL
                val s2 = s1 + ci; val o2 = s2 < s1
                r[i] = s2; c = o1 || o2
            }
            return U256(r) to c
        }
        fun subb(a: U256, b: U256): Pair<U256, Boolean> {
            val r = ULongArray(4); var c = false
            for (i in 0 until 4) {
                val s1 = a.l[i] - b.l[i]; val o1 = a.l[i] < b.l[i]
                val ci = if (c) 1uL else 0uL
                val s2 = s1 - ci; val o2 = s1 < ci
                r[i] = s2; c = o1 || o2
            }
            return U256(r) to c
        }
        fun mulWide(a: U256, b: U256): ULongArray {
            val r = ULongArray(8)
            for (i in 0 until 4) {
                var carry = 0uL
                for (j in 0 until 4) {
                    val (hi, lo) = mul64(a.l[i], b.l[j])
                    val s1 = r[i + j] + lo; val o1 = s1 < r[i + j]
                    val s2 = s1 + carry; val o2 = s2 < s1
                    r[i + j] = s2
                    carry = hi + (if (o1) 1uL else 0uL) + (if (o2) 1uL else 0uL)
                }
                r[i + 4] = carry
            }
            return r
        }
    }
}

/** Arithmetic modulo a 256-bit modulus, plain shift-and-subtract reduction. */
class Mod(val m: U256) {
    fun reduce(a: U256): U256 = if (U256.less(a, m)) a else U256.subb(a, m).first
    fun add(a: U256, b: U256): U256 {
        val (s, c) = U256.addc(a, b)
        return if (c || !U256.less(s, m)) U256.subb(s, m).first else s
    }
    fun sub(a: U256, b: U256): U256 {
        val (d, borrow) = U256.subb(a, b)
        return if (borrow) U256.addc(d, m).first else d
    }
    fun neg(a: U256): U256 = if (a.isZero) a else U256.subb(m, a).first
    fun mul(a: U256, b: U256): U256 {
        val w = U256.mulWide(a, b)
        var r = U256.zero
        for (i in 511 downTo 0) {
            val (d, c) = U256.addc(r, r)
            r = if (c || !U256.less(d, m)) U256.subb(d, m).first else d
            if (((w[i / 64] shr (i % 64)) and 1uL) == 1uL) r = add(r, U256.one)
        }
        return r
    }
    fun pow(a: U256, e: U256): U256 {
        var r = U256.one; var started = false
        for (i in 255 downTo 0) {
            if (started) r = mul(r, r)
            if (e.bit(i)) { r = if (started) mul(r, a) else a; started = true }
        }
        return r
    }
    fun inv(a: U256): U256 = pow(a, U256.subb(m, U256(2u)).first)
}

object Secp256k1 {
    private fun hx(s: String) = ByteArray(s.length / 2) { ((Character.digit(s[it * 2], 16) shl 4) or Character.digit(s[it * 2 + 1], 16)).toByte() }
    val p = U256.be(hx("fffffffffffffffffffffffffffffffffffffffffffffffffffffffefffffc2f"))!!
    val n = U256.be(hx("fffffffffffffffffffffffffffffffebaaedce6af48a03bbfd25e8cd0364141"))!!
    val gx = U256.be(hx("79be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798"))!!
    val gy = U256.be(hx("483ada7726a3c4655da4fbfc0e1108a8fd17b448a68554199c47d08ffb10d4b8"))!!
    val N = Mod(n)

    /** The field of the curve, with the fast reduction its prime allows: 2^256 = 0x1000003D1 (mod p). */
    object F {
        private const val K = 0x1000003D1uL
        val m = Mod(p)
        fun add(a: U256, b: U256) = m.add(a, b)
        fun sub(a: U256, b: U256) = m.sub(a, b)
        fun neg(a: U256) = m.neg(a)
        fun mul(a: U256, b: U256): U256 {
            val w = U256.mulWide(a, b)
            val r = ULongArray(5); var carry = 0uL
            for (i in 0 until 4) {
                val (hi, lo) = U256.mul64(w[i + 4], K)
                val s1 = w[i] + lo; val o1 = s1 < w[i]
                val s2 = s1 + carry; val o2 = s2 < s1
                r[i] = s2
                carry = hi + (if (o1) 1uL else 0uL) + (if (o2) 1uL else 0uL)
            }
            r[4] = carry
            val (hi, lo) = U256.mul64(r[4], K)
            val out = ULongArray(4)
            var s = r[0] + lo; var o = s < r[0]
            out[0] = s
            var c = if (o) 1uL else 0uL
            s = r[1] + hi; o = s < r[1]
            val s2b = s + c; val o2b = s2b < s
            out[1] = s2b; c = (if (o) 1uL else 0uL) + (if (o2b) 1uL else 0uL)
            s = r[2] + c; o = s < r[2]
            out[2] = s; c = if (o) 1uL else 0uL
            s = r[3] + c; o = s < r[3]
            out[3] = s
            var v = U256(out)
            if (o) v = U256.addc(v, U256(K)).first
            return m.reduce(m.reduce(v))
        }
        fun sqr(a: U256) = mul(a, a)
        fun pow(a: U256, e: U256): U256 {
            var r = U256.one
            for (i in 255 downTo 0) { r = mul(r, r); if (e.bit(i)) r = mul(r, a) }
            return r
        }
        fun inv(a: U256): U256 = pow(a, U256.subb(p, U256(2u)).first)
        fun sqrt(a: U256): U256? {
            val e = U256.be(hx("3fffffffffffffffffffffffffffffffffffffffffffffffffffffffbfffff0c"))!!   // (p+1)/4
            val r = pow(a, e)
            return if (mul(r, r) == a) r else null
        }
    }

    /** A point in Jacobian coordinates; z = 0 is the point at infinity. */
    class Point(val x: U256, val y: U256, val z: U256) {
        val isInfinity: Boolean get() = z.isZero
        fun doubled(): Point {
            if (isInfinity || y.isZero) return infinity
            val a = F.sqr(x); val b = F.sqr(y); val c = F.sqr(b)
            var d = F.sub(F.sqr(F.add(x, b)), F.add(a, c)); d = F.add(d, d)
            val e = F.add(F.add(a, a), a); val ff = F.sqr(e)
            val x3 = F.sub(ff, F.add(d, d))
            var c8 = F.add(c, c); c8 = F.add(c8, c8); c8 = F.add(c8, c8)
            val y3 = F.sub(F.mul(e, F.sub(d, x3)), c8)
            val yz = F.mul(y, z)
            return Point(x3, y3, F.add(yz, yz))
        }
        fun adding(q: Point): Point {
            if (isInfinity) return q
            if (q.isInfinity) return this
            val z1z1 = F.sqr(z); val z2z2 = F.sqr(q.z)
            val u1 = F.mul(x, z2z2); val u2 = F.mul(q.x, z1z1)
            val s1 = F.mul(y, F.mul(q.z, z2z2)); val s2 = F.mul(q.y, F.mul(z, z1z1))
            if (u1 == u2) return if (s1 == s2) doubled() else infinity
            val h = F.sub(u2, u1); val r = F.sub(s2, s1)
            val h2 = F.sqr(h); val h3 = F.mul(h, h2); val v = F.mul(u1, h2)
            val x3 = F.sub(F.sub(F.sqr(r), h3), F.add(v, v))
            val y3 = F.sub(F.mul(r, F.sub(v, x3)), F.mul(s1, h3))
            return Point(x3, y3, F.mul(h, F.mul(z, q.z)))
        }
        fun multiplied(k: U256): Point {
            var r = infinity
            for (i in 255 downTo 0) { r = r.doubled(); if (k.bit(i)) r = r.adding(this) }
            return r
        }
        val affine: Pair<U256, U256>? get() {
            if (isInfinity) return null
            val zi = F.inv(z); val zi2 = F.sqr(zi)
            return F.mul(x, zi2) to F.mul(y, F.mul(zi, zi2))
        }
        companion object {
            val infinity = Point(U256.one, U256.one, U256.zero)
            val g = Point(gx, gy, U256.one)
        }
    }

    /** A compressed public key (33 bytes) as a point; null when not on the curve. */
    fun point(pub: ByteArray): Point? {
        if (pub.size != 33 || (pub[0].toInt() != 2 && pub[0].toInt() != 3)) return null
        val x = U256.be(pub.copyOfRange(1, 33)) ?: return null
        if (!U256.less(x, p)) return null
        var y = F.sqrt(F.add(F.mul(F.sqr(x), x), U256(7u))) ?: return null
        if (y.isOdd != (pub[0].toInt() == 3)) y = F.neg(y)
        return Point(x, y, U256.one)
    }

    fun compressed(pt: Point): ByteArray? {
        val (x, y) = pt.affine ?: return null
        return byteArrayOf(if (y.isOdd) 3 else 2) + x.be
    }

    fun isValidPublicKey(pub: ByteArray): Boolean = point(pub) != null

    /** pub + tweak*G: the BIP-32 public child. null when out of range or infinity. */
    fun tweakAdd(pub: ByteArray, tweak: ByteArray): ByteArray? {
        val pt = point(pub) ?: return null
        val t = U256.be(tweak) ?: return null
        if (!U256.less(t, n)) return null
        return compressed(Point.g.multiplied(t).adding(pt))
    }

    /** Check an ECDSA signature (r, s as 32 bytes each) over a 32-byte hash. */
    fun verify(pub: ByteArray, hash: ByteArray, r: ByteArray, s: ByteArray): Boolean {
        val q = point(pub) ?: return false
        val z = U256.be(hash) ?: return false
        val rr = U256.be(r) ?: return false
        val ss = U256.be(s) ?: return false
        if (rr.isZero || ss.isZero || !U256.less(rr, n) || !U256.less(ss, n)) return false
        val w = N.inv(ss)
        val u1 = N.mul(N.reduce(z), w); val u2 = N.mul(rr, w)
        val a = Point.g.multiplied(u1).adding(q.multiplied(u2)).affine ?: return false
        return N.reduce(a.first) == rr
    }

    /** A DER signature (without the sighash byte) as (r, s), each 32 bytes. */
    fun parseDER(der: ByteArray): Pair<ByteArray, ByteArray>? {
        val b = der.map { it.toInt() and 0xFF }
        if (b.size < 8 || b[0] != 0x30 || b[1] != b.size - 2 || b[2] != 0x02) return null
        val rl = b[3]
        if (4 + rl + 2 > b.size || b[4 + rl] != 0x02) return null
        val sl = b[5 + rl]
        if (6 + rl + sl != b.size) return null
        fun pad(from: Int, len: Int): ByteArray? {
            var t = der.copyOfRange(from, from + len).dropWhile { it.toInt() == 0 }
            return if (t.size <= 32) ByteArray(32 - t.size) + t.toByteArray() else null
        }
        val rr = pad(4, rl) ?: return null
        val ss = pad(6 + rl, sl) ?: return null
        return rr to ss
    }
}
