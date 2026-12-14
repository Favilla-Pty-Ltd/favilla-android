// BtcHDKey.kt - extended public keys (BIP-32) and the networks they belong to.
// Public derivation only: the private keys never leave the KEY. The Kotlin twin
// of BitcoinCore's HDKey.swift, tested on Linux.
package io.favillakey.protocol

enum class BitcoinNetwork(val hrp: String, val p2pkh: Int, val p2sh: Int, val xpubVersion: Long, val coin: Long) {
    MAINNET("bc", 0x00, 0x05, 0x0488B21EL, 0),
    TESTNET("tb", 0x6F, 0xC4, 0x043587CFL, 1),
}

class HDKey(
    val depth: Int,
    val parentFingerprint: ByteArray,  // 4 bytes
    val childNumber: Long,
    val chainCode: ByteArray,          // 32 bytes
    val publicKey: ByteArray,          // 33 bytes, compressed
    val network: BitcoinNetwork,
) {
    /** The standard spelling: xpub on mainnet, tpub on testnet. */
    val base58: String get() {
        val v = network.xpubVersion
        val d = ArrayList<Byte>()
        d.addAll(listOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte(), depth.toByte()))
        d.addAll(parentFingerprint.toList())
        d.addAll(listOf((childNumber shr 24).toByte(), (childNumber shr 16).toByte(), (childNumber shr 8).toByte(), childNumber.toByte()))
        d.addAll(chainCode.toList()); d.addAll(publicKey.toList())
        return Base58.checkEncode(d.toByteArray())
    }

    /** The first four bytes of hash160 of the key: what a child records as its parent. */
    val fingerprint: ByteArray get() = BtcHash.hash160(publicKey).copyOfRange(0, 4)

    /** Public child derivation (not hardened). null for a hardened index or the rare invalid child. */
    fun child(i: Long): HDKey? {
        if (i >= 0x80000000L) return null
        val data = publicKey + byteArrayOf((i shr 24).toByte(), (i shr 16).toByte(), (i shr 8).toByte(), i.toByte())
        val I = BtcHash.hmacSHA512(chainCode, data)
        val pub = Secp256k1.tweakAdd(publicKey, I.copyOfRange(0, 32)) ?: return null
        return HDKey(depth + 1 and 0xFF, fingerprint, i, I.copyOfRange(32, 64), pub, network)
    }

    fun derive(path: List<Long>): HDKey? {
        var k: HDKey? = this
        for (i in path) { k = k?.child(i) ?: return null }
        return k
    }

    companion object {
        /** xpub/tpub plain, ypub/upub p2sh-p2wpkh, zpub/vpub p2wpkh, Ypub/Upub p2sh-p2wsh, Zpub/Vpub p2wsh. */
        private val versions: Map<Long, BitcoinNetwork> = mapOf(
            0x0488B21EL to BitcoinNetwork.MAINNET, 0x049D7CB2L to BitcoinNetwork.MAINNET, 0x04B24746L to BitcoinNetwork.MAINNET,
            0x0295B43FL to BitcoinNetwork.MAINNET, 0x02AA7ED3L to BitcoinNetwork.MAINNET,
            0x043587CFL to BitcoinNetwork.TESTNET, 0x044A5262L to BitcoinNetwork.TESTNET, 0x045F1CF6L to BitcoinNetwork.TESTNET,
            0x024289EFL to BitcoinNetwork.TESTNET, 0x02575483L to BitcoinNetwork.TESTNET,
        )

        /** Any of the xpub spellings (xpub, zpub, Zpub, tpub...). The key bytes are the same. */
        fun fromBase58(s: String): HDKey? {
            val d = Base58.checkDecode(s.trim()) ?: return null
            if (d.size != 78) return null
            fun u(i: Int) = d[i].toLong() and 0xFF
            val v = (u(0) shl 24) or (u(1) shl 16) or (u(2) shl 8) or u(3)
            val net = versions[v] ?: return null
            if (!Secp256k1.isValidPublicKey(d.copyOfRange(45, 78))) return null
            return HDKey(
                depth = d[4].toInt() and 0xFF,
                parentFingerprint = d.copyOfRange(5, 9),
                childNumber = (u(9) shl 24) or (u(10) shl 16) or (u(11) shl 8) or u(12),
                chainCode = d.copyOfRange(13, 45),
                publicKey = d.copyOfRange(45, 78),
                network = net,
            )
        }
    }
}

/** A derivation path such as m/84'/0'/0', hardened steps with the top bit set. */
object BIP32Path {
    const val HARDENED = 0x80000000L

    /** "84h/0h/0h", "m/48'/0'/0'/2'", "84H/0H/0H" all read the same. */
    fun parse(s: String): List<Long>? {
        val out = ArrayList<Long>()
        for (part in s.split("/")) {
            if (part == "m" || part == "M" || part.isEmpty()) continue
            var p = part; var hard = false
            val last = p.lastOrNull()
            if (last != null && "'hH".contains(last)) { hard = true; p = p.dropLast(1) }
            val v = p.toLongOrNull() ?: return null
            if (v < 0 || v >= HARDENED) return null
            out.add(if (hard) v or HARDENED else v)
        }
        return out
    }

    /** The descriptor spelling: 84h/0h/0h. */
    fun text(path: List<Long>): String =
        path.joinToString("/") { if (it >= HARDENED) "${it - HARDENED}h" else "$it" }
}
