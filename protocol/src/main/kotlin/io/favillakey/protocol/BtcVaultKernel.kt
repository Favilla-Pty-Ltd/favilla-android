// BtcVaultKernel.kt - what the graphics kernel of the vault search works from,
// and the same sums written out for the processor (firmware issue #115 item 5).
// Twin of favilla-ios BitcoinCore/Sources/FavillaBitcoin/VaultKernel.swift.
//
// The kernel is only a sieve. For each locktime it finishes the two BIP-143
// digests of the strictest position from their SHA-256 midstates and asks, on
// the top 64 bits alone and with room to spare, whether any entry could pass
// there. A mistake in the kernel can lose a solution, never invent one; the
// processor then runs the exact test (VaultSpend.solve) on what comes through.
package io.favillakey.protocol

class VaultKernel(
    val z1: Half,               // the position's own digest
    val z0: Half,               // the next one
    val shift: Int,             // a try passes when d + v lands within 2^shift of zero, either side
    val tableHi: UIntArray,     // the top 64 bits of each entry-and-sign's v, sorted
    val tableLo: UIntArray,
) {
    /** One of the two digests: the SHA-256 state after the whole blocks of the preimage, the last one or two
     *  blocks as big-endian words with the locktime's four bytes left zero, and where those bytes go. */
    class Half(val mid: UIntArray, val block: UIntArray, val blocks: Int, val offset: Int)

    /** The kernel's test for one locktime, in the same 32-bit steps the shader takes. */
    fun passes(lt: UInt): Boolean {
        val a = digest(z1, lt); val b = digest(z0, lt)
        // b - a over 256 bits, wrapping; only the top 65 bits are kept
        var borrow = 0u
        val df = UIntArray(8)
        for (i in 7 downTo 0) {
            val x = b[i]; val y = a[i]
            val d1 = x - y
            val d2 = d1 - borrow
            borrow = if (x < y || d1 < borrow) 1u else 0u
            df[i] = d2
        }
        // twice that: the top 64 bits of d (give or take a few, which the room in `shift` covers)
        val dHi = (df[0] shl 1) or (df[1] shr 31)
        val dLo = (df[1] shl 1) or (df[2] shr 31)
        // x = -d - 2^shift; a table value v passes when v - x < 2^(shift + 1), all modulo 2^64
        val s = (dHi.toULong() shl 32) or dLo.toULong()
        val room = 1uL shl shift
        val x = (0uL - s) - room
        val n = tableHi.size
        var lo = 0; var hi = n
        while (lo < hi) {
            val mid = (lo + hi) / 2
            val v = (tableHi[mid].toULong() shl 32) or tableLo[mid].toULong()
            if (v < x) lo = mid + 1 else hi = mid
        }
        val at = if (lo == n) 0 else lo
        val v = (tableHi[at].toULong() shl 32) or tableLo[at].toULong()
        val limit = 1uL shl (shift + 1)
        return (v - x) < limit
    }

    companion object {
        private val k = uintArrayOf(
            0x428a2f98u, 0x71374491u, 0xb5c0fbcfu, 0xe9b5dba5u, 0x3956c25bu, 0x59f111f1u, 0x923f82a4u, 0xab1c5ed5u,
            0xd807aa98u, 0x12835b01u, 0x243185beu, 0x550c7dc3u, 0x72be5d74u, 0x80deb1feu, 0x9bdc06a7u, 0xc19bf174u,
            0xe49b69c1u, 0xefbe4786u, 0x0fc19dc6u, 0x240ca1ccu, 0x2de92c6fu, 0x4a7484aau, 0x5cb0a9dcu, 0x76f988dau,
            0x983e5152u, 0xa831c66du, 0xb00327c8u, 0xbf597fc7u, 0xc6e00bf3u, 0xd5a79147u, 0x06ca6351u, 0x14292967u,
            0x27b70a85u, 0x2e1b2138u, 0x4d2c6dfcu, 0x53380d13u, 0x650a7354u, 0x766a0abbu, 0x81c2c92eu, 0x92722c85u,
            0xa2bfe8a1u, 0xa81a664bu, 0xc24b8b70u, 0xc76c51a3u, 0xd192e819u, 0xd6990624u, 0xf40e3585u, 0x106aa070u,
            0x19a4c116u, 0x1e376c08u, 0x2748774cu, 0x34b0bcb5u, 0x391c0cb3u, 0x4ed8aa4au, 0x5b9cca4fu, 0x682e6ff3u,
            0x748f82eeu, 0x78a5636fu, 0x84c87814u, 0x8cc70208u, 0x90befffau, 0xa4506cebu, 0xbef9a3f7u, 0xc67178f2u)
        private val iv = uintArrayOf(0x6a09e667u, 0xbb67ae85u, 0x3c6ef372u, 0xa54ff53au, 0x510e527fu, 0x9b05688cu, 0x1f83d9abu, 0x5be0cd19u)

        private fun rotr(x: UInt, n: Int): UInt = (x shr n) or (x shl (32 - n))

        /** One SHA-256 block (16 big-endian words at `off`) into the state. */
        private fun compress(state: UIntArray, block: UIntArray, off: Int) {
            val w = UIntArray(64)
            for (i in 0 until 16) w[i] = block[off + i]
            for (i in 16 until 64) {
                val x = w[i - 15]; val y = w[i - 2]
                val s0 = rotr(x, 7) xor rotr(x, 18) xor (x shr 3)
                val s1 = rotr(y, 17) xor rotr(y, 19) xor (y shr 10)
                w[i] = w[i - 16] + s0 + w[i - 7] + s1
            }
            var a = state[0]; var b = state[1]; var c = state[2]; var d = state[3]
            var e = state[4]; var f = state[5]; var g = state[6]; var h = state[7]
            for (i in 0 until 64) {
                val s1 = rotr(e, 6) xor rotr(e, 11) xor rotr(e, 25)
                val ch = (e and f) xor (e.inv() and g)
                val t1 = h + s1 + ch + k[i] + w[i]
                val s0 = rotr(a, 2) xor rotr(a, 13) xor rotr(a, 22)
                val maj = (a and b) xor (a and c) xor (b and c)
                val t2 = s0 + maj
                h = g; g = f; f = e; e = d + t1; d = c; c = b; b = a; a = t1 + t2
            }
            state[0] += a; state[1] += b; state[2] += c; state[3] += d
            state[4] += e; state[5] += f; state[6] += g; state[7] += h
        }

        private fun words(bytes: ByteArray): UIntArray {
            val out = UIntArray(bytes.size / 4)
            var i = 0
            while (i + 3 < bytes.size) {
                out[i / 4] = (bytes[i].toUInt() and 0xFFu shl 24) or (bytes[i + 1].toUInt() and 0xFFu shl 16) or
                    (bytes[i + 2].toUInt() and 0xFFu shl 8) or (bytes[i + 3].toUInt() and 0xFFu)
                i += 4
            }
            return out
        }

        /** The midstate and last block(s) of SHA-256 over `head` + locktime (4) + sighash type (01 00 00 00). */
        fun half(head: ByteArray): Half {
            val whole = head.size / 64
            val state = iv.copyOf()
            val w = words(head.copyOfRange(0, whole * 64))
            for (i in 0 until whole) compress(state, w, i * 16)
            val rest = ArrayList<Byte>()
            for (i in whole * 64 until head.size) rest.add(head[i])
            val offset = rest.size
            for (x in intArrayOf(0, 0, 0, 0, 1, 0, 0, 0, 0x80)) rest.add(x.toByte())
            val blocks = if (rest.size + 8 <= 64) 1 else 2
            while (rest.size < blocks * 64 - 8) rest.add(0)
            val bits = (head.size + 8).toLong() * 8
            for (n in 0 until 8) rest.add(((bits shr (56 - 8 * n)) and 0xFF).toByte())
            val blockWords = words(rest.toByteArray())
            val block = UIntArray(32)
            for (i in blockWords.indices) block[i] = blockWords[i]
            return Half(state, block, blocks, offset)
        }

        /** SHA256(SHA256(preimage)) for one locktime: the digest as eight big-endian words, most significant first. */
        fun digest(h: Half, lt: UInt): UIntArray {
            val block = h.block.copyOf()
            for (kk in 0 until 4) {
                val pos = h.offset + kk
                val byte = (lt shr (8 * kk)) and 0xffu
                block[pos shr 2] = block[pos shr 2] or (byte shl (24 - 8 * (pos and 3)))
            }
            val state = h.mid.copyOf()
            compress(state, block, 0)
            if (h.blocks == 2) compress(state, block, 16)
            val second = iv.copyOf()
            val tail = uintArrayOf(state[0], state[1], state[2], state[3], state[4], state[5], state[6], state[7],
                0x80000000u, 0u, 0u, 0u, 0u, 0u, 0u, 256u)
            compress(second, tail, 0)
            return second
        }
    }
}
