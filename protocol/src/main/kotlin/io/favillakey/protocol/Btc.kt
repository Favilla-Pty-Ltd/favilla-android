// Btc.kt - the first BITCOIN foundations: hashes (SHA-256, double SHA-256,
// HASH160, a pure RIPEMD-160), Base58Check, and Bech32 / Bech32m segwit
// addresses (BIP-173, BIP-350). The Kotlin twin of the iPhone app's
// BitcoinCore Hashes.swift and Encoding.swift, byte-for-byte, tested on Linux.
// No secp256k1 here: these encode hashes and programs that are given.
package io.favillakey.protocol

import java.security.MessageDigest

object BtcHash {
    fun sha256(d: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(d)
    fun sha256d(d: ByteArray): ByteArray = sha256(sha256(d))
    fun hash160(d: ByteArray): ByteArray = ripemd160(sha256(d))
    fun hmacSHA512(key: ByteArray, d: ByteArray): ByteArray {
        val mac = javax.crypto.Mac.getInstance("HmacSHA512")
        mac.init(javax.crypto.spec.SecretKeySpec(key, "HmacSHA512"))
        return mac.doFinal(d)
    }

    fun ripemd160(message: ByteArray): ByteArray {
        val h = uintArrayOf(0x67452301u, 0xEFCDAB89u, 0x98BADCFEu, 0x10325476u, 0xC3D2E1F0u)
        val r1 = intArrayOf(0,1,2,3,4,5,6,7,8,9,10,11,12,13,14,15, 7,4,13,1,10,6,15,3,12,0,9,5,2,14,11,8, 3,10,14,4,9,15,8,1,2,7,0,6,13,11,5,12, 1,9,11,10,0,8,12,4,13,3,7,15,14,5,6,2, 4,0,5,9,7,12,2,10,14,1,3,8,11,6,15,13)
        val r2 = intArrayOf(5,14,7,0,9,2,11,4,13,6,15,8,1,10,3,12, 6,11,3,7,0,13,5,10,14,15,8,12,4,9,1,2, 15,5,1,3,7,14,6,9,11,8,12,2,10,0,4,13, 8,6,4,1,3,11,15,0,5,12,2,13,9,7,10,14, 12,15,10,4,1,5,8,7,6,2,13,14,0,3,9,11)
        val s1 = intArrayOf(11,14,15,12,5,8,7,9,11,13,14,15,6,7,9,8, 7,6,8,13,11,9,7,15,7,12,15,9,11,7,13,12, 11,13,6,7,14,9,13,15,14,8,13,6,5,12,7,5, 11,12,14,15,14,15,9,8,9,14,5,6,8,6,5,12, 9,15,5,11,6,8,13,12,5,12,13,14,11,8,5,6)
        val s2 = intArrayOf(8,9,9,11,13,15,15,5,7,7,8,11,14,14,12,6, 9,13,15,7,12,8,9,11,7,7,12,7,6,15,13,11, 9,7,15,11,8,6,6,14,12,13,5,14,13,13,7,5, 15,5,8,11,14,14,6,14,6,9,12,9,12,5,15,8, 8,5,12,9,12,5,14,6,8,13,6,5,15,13,11,11)
        val k1 = uintArrayOf(0x00000000u, 0x5A827999u, 0x6ED9EBA1u, 0x8F1BBCDCu, 0xA953FD4Eu)
        val k2 = uintArrayOf(0x50A28BE6u, 0x5C4DD124u, 0x6D703EF3u, 0x7A6D76E9u, 0x00000000u)
        fun f(j: Int, x: UInt, y: UInt, z: UInt): UInt = when (j / 16) {
            0 -> x xor y xor z
            1 -> (x and y) or (x.inv() and z)
            2 -> (x or y.inv()) xor z
            3 -> (x and z) or (y and z.inv())
            else -> x xor (y or z.inv())
        }
        fun rol(x: UInt, n: Int): UInt = (x shl n) or (x shr (32 - n))
        var m = message.copyOf()
        val bits = m.size.toLong() * 8
        m += 0x80.toByte()
        while (m.size % 64 != 56) m += 0.toByte()
        val tail = ByteArray(8) { ((bits ushr (8 * it)) and 0xFF).toByte() }
        m += tail
        var block = 0
        while (block < m.size) {
            val x = UIntArray(16) { i ->
                (m[block + 4 * i].toUInt() and 0xFFu) or
                ((m[block + 4 * i + 1].toUInt() and 0xFFu) shl 8) or
                ((m[block + 4 * i + 2].toUInt() and 0xFFu) shl 16) or
                ((m[block + 4 * i + 3].toUInt() and 0xFFu) shl 24)
            }
            var a1 = h[0]; var b1 = h[1]; var c1 = h[2]; var d1 = h[3]; var e1 = h[4]
            var a2 = h[0]; var b2 = h[1]; var c2 = h[2]; var d2 = h[3]; var e2 = h[4]
            for (j in 0 until 80) {
                var t = rol(a1 + f(j, b1, c1, d1) + x[r1[j]] + k1[j / 16], s1[j]) + e1
                a1 = e1; e1 = d1; d1 = rol(c1, 10); c1 = b1; b1 = t
                t = rol(a2 + f(79 - j, b2, c2, d2) + x[r2[j]] + k2[j / 16], s2[j]) + e2
                a2 = e2; e2 = d2; d2 = rol(c2, 10); c2 = b2; b2 = t
            }
            val t = h[1] + c1 + d2
            h[1] = h[2] + d1 + e2; h[2] = h[3] + e1 + a2; h[3] = h[4] + a1 + b2; h[4] = h[0] + b1 + c2; h[0] = t
            block += 64
        }
        val out = ByteArray(20)
        for (v in 0 until 5) for (i in 0 until 4) out[v * 4 + i] = ((h[v] shr (8 * i)) and 0xFFu).toByte()
        return out
    }
}

object Base58 {
    private val alphabet = "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz".toByteArray()

    fun encode(d: ByteArray): String {
        val bytes = d.copyOf()
        var zeros = 0
        while (zeros < bytes.size && bytes[zeros].toInt() == 0) zeros++
        val out = ArrayList<Byte>()
        var start = zeros
        while (start < bytes.size) {
            var rem = 0
            for (i in start until bytes.size) {
                val v = rem * 256 + (bytes[i].toInt() and 0xFF)
                bytes[i] = (v / 58).toByte(); rem = v % 58
            }
            out.add(alphabet[rem])
            while (start < bytes.size && bytes[start].toInt() == 0) start++
        }
        val lead = ByteArray(zeros) { alphabet[0] }
        return String(lead + out.reversed().toByteArray(), Charsets.US_ASCII)
    }

    fun decode(s: String): ByteArray? {
        val num = ArrayList<Int>()      // big-endian base 256
        var zeros = 0; var leading = true
        for (c in s.toByteArray(Charsets.US_ASCII)) {
            val v = alphabet.indexOf(c); if (v < 0) return null
            if (leading && v == 0) { zeros++; continue }
            leading = false
            var carry = v
            for (i in num.indices.reversed()) {
                val x = num[i] * 58 + carry
                num[i] = x and 0xFF; carry = x shr 8
            }
            while (carry > 0) { num.add(0, carry and 0xFF); carry = carry shr 8 }
        }
        return ByteArray(zeros) + ByteArray(num.size) { num[it].toByte() }
    }

    fun checkEncode(payload: ByteArray): String = encode(payload + BtcHash.sha256d(payload).copyOfRange(0, 4))

    fun checkDecode(s: String): ByteArray? {
        val d = decode(s) ?: return null
        if (d.size < 4) return null
        val body = d.copyOfRange(0, d.size - 4)
        return if (BtcHash.sha256d(body).copyOfRange(0, 4).contentEquals(d.copyOfRange(d.size - 4, d.size))) body else null
    }
}

// Base58Check and the SHA/RIPEMD hashes above join the Bech32 object that
// already lives in Vault.kt (the quantum vault uses it); its `address` and
// `decodeAddress` (added there) cover Bech32 v0 and Bech32m v1+.
