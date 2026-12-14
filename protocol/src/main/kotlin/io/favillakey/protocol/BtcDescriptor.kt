// BtcDescriptor.kt - what a wallet is, written as an output descriptor:
// wpkh([fp/84h/0h/0h]xpub/<0;1>/*) for the KEY's single-sig wallet and
// wsh(sortedmulti(m,[fp/48h/0h/0h/2h]xpub/<0;1>/*,...)) for multisig, the two
// shapes the Favilla KEY signs for. Addresses and scripts are derived from it.
// Twin of favilla-ios BitcoinCore/Sources/FavillaBitcoin/Descriptor.swift.
package io.favillakey.protocol

import java.security.MessageDigest

/** "[fp/path]xpub", with or without a children part after it. */
data class DescriptorKey(
    val fingerprint: ByteArray,     // the master key's fingerprint, 4 bytes
    val path: List<Long>,           // from the master key to this account key
    val key: HDKey,
) {
    /** [fp/84h/0h/0h]xpub... (no children part). */
    val text: String
        get() {
            val o = if (path.isEmpty()) fingerprint.hex() else fingerprint.hex() + "/" + BIP32Path.text(path)
            return "[$o]${key.base58}"
        }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is DescriptorKey) return false
        return fingerprint.contentEquals(other.fingerprint) && path == other.path &&
            key.publicKey.contentEquals(other.key.publicKey) && key.chainCode.contentEquals(other.key.chainCode)
    }

    override fun hashCode(): Int = key.publicKey.contentHashCode()

    companion object {
        /** "[fp/path]xpub", with or without a children part after it; a bare xpub has no origin (fingerprint 00000000). */
        fun parse(s: String): DescriptorKey? {
            var t = s.trim()
            var fp = bytesOf(0, 0, 0, 0)
            var p = emptyList<Long>()
            if (t.startsWith("[")) {
                val close = t.indexOf(']')
                if (close < 0) return null
                val origin = t.substring(1, close)
                val parts = origin.split("/", limit = 2)
                val f = parts.firstOrNull()?.let { runCatching { it.unhex() }.getOrNull() } ?: return null
                if (f.size != 4) return null
                fp = f
                if (parts.size == 2) { p = BIP32Path.parse(parts[1]) ?: return null }
                t = t.substring(close + 1)
            }
            // children: /<0;1>/*, /0/*, /{0,1}/* or nothing. The wallet always uses 0 for receive and 1 for change.
            val keyPart = t.split("/").firstOrNull() ?: ""
            val k = HDKey.fromBase58(keyPart) ?: return null
            return DescriptorKey(fp, p, k)
        }
    }
}

/** The receive (0) and change (1) keys under each account key, worked out once: every address needs one. */
internal object ChainKeys {
    private val cache = HashMap<String, HDKey>()
    @Synchronized
    fun chain(account: HDKey, change: Boolean): HDKey? {
        val id = (account.publicKey + account.chainCode + byteArrayOf(if (change) 1 else 0)).hex()
        cache[id]?.let { return it }
        val k = account.child(if (change) 1L else 0L) ?: return null
        cache[id] = k
        return k
    }
}

class Descriptor private constructor(
    /** wpkh, wshSortedMulti(m), addressOnly (no keys, only numbered addresses from the KEY),
     *  vault (a quantum-safe vault's one address, proved from the KEY's public lock). */
    val kind: Kind,
    val keys: List<DescriptorKey>,
    val addresses: AddressSet? = null,
    val vault: VaultLock? = null,
) {
    sealed class Kind {
        object Wpkh : Kind()
        data class WshSortedMulti(val m: Int) : Kind()
        object AddressOnly : Kind()
        object Vault : Kind()
    }

    val isAddressOnly: Boolean get() = kind == Kind.AddressOnly
    val isVault: Boolean get() = kind == Kind.Vault
    val isMultisig: Boolean get() = kind is Kind.WshSortedMulti
    val threshold: Int get() = (kind as? Kind.WshSortedMulti)?.m ?: 1

    /** The KEY this wallet belongs to: its master key fingerprint (the first cosigner's, in a multisig). */
    val fingerprint: ByteArray get() = addresses?.fingerprint ?: keys.firstOrNull()?.fingerprint ?: ByteArray(4)
    val network: BitcoinNetwork get() = keys.firstOrNull()?.key?.network ?: BitcoinNetwork.MAINNET

    /** The canonical text, without the checksum. */
    val text: String
        get() {
            val ks = keys.map { it.text + "/<0;1>/*" }
            return when (val k = kind) {
                // Not a descriptor anyone else reads: how this wallet keeps its addresses (the batch format, as hex).
                Kind.AddressOnly -> "fvab(${addresses?.serialized()?.hex() ?: ""})"
                // Not a descriptor anyone else reads either: the vault's public lock as the KEY showed it, as hex.
                Kind.Vault -> "fvpl(${vault?.serialized?.hex() ?: ""})"
                Kind.Wpkh -> "wpkh(${ks[0]})"
                is Kind.WshSortedMulti -> "wsh(sortedmulti(${k.m},${ks.joinToString(",")}))"
            }
        }

    val textWithChecksum: String get() { val t = text; return t + "#" + (checksum(t) ?: "") }

    // MARK: Scripts and addresses

    /** The public keys at one address, in script order (sorted for multisig), each with the descriptor key it came from. */
    fun derived(change: Boolean, index: Long): List<Pair<ByteArray, DescriptorKey>>? {
        if (isAddressOnly || isVault) return null      // no public key is known until a coin is spent; a vault has none
        val out = ArrayList<Pair<ByteArray, DescriptorKey>>()
        for (k in keys) {
            val c = ChainKeys.chain(k.key, change)?.child(index) ?: return null
            out.add(c.publicKey to k)
        }
        if (isMultisig) out.sortWith { a, b -> lexCompare(a.first, b.first) }
        return out
    }

    /** OP_m <keys> OP_n OP_CHECKMULTISIG for a multisig address; null for single-sig. */
    fun witnessScript(change: Boolean, index: Long): ByteArray? {
        val m = (kind as? Kind.WshSortedMulti)?.m ?: return null
        val ks = derived(change, index) ?: return null
        val s = java.io.ByteArrayOutputStream()
        s.write(0x50 + m)
        for (k in ks) { s.write(33); s.write(k.first) }
        s.write(0x50 + ks.size); s.write(0xAE)
        return s.toByteArray()
    }

    fun scriptPubKey(change: Boolean, index: Long): ByteArray? = when (kind) {
        Kind.Vault -> {
            // One address, for one deposit: receive address 0 and nothing else.
            if (!change && index == 0L) vault?.scriptPubKey else null
        }
        Kind.AddressOnly -> addresses?.program(change, index)?.let { bytesOf(0x00, 0x14) + it }
        Kind.Wpkh -> derived(change, index)?.firstOrNull()?.let { bytesOf(0x00, 0x14) + BtcHash.hash160(it.first) }
        is Kind.WshSortedMulti -> witnessScript(change, index)?.let { bytesOf(0x00, 0x20) + BtcHash.sha256(it) }
    }

    fun address(change: Boolean, index: Long): String? = scriptPubKey(change, index)?.let { Script.address(it, network) }

    companion object {
        fun wpkh(key: DescriptorKey) = Descriptor(Kind.Wpkh, listOf(key))
        fun multisig(m: Int, keys: List<DescriptorKey>) = Descriptor(Kind.WshSortedMulti(m), keys)
        fun addressOnly(set: AddressSet) = Descriptor(Kind.AddressOnly, emptyList(), addresses = set)
        fun vault(lock: VaultLock) = Descriptor(Kind.Vault, emptyList(), vault = lock)

        /** The levels kept: a KEY's V1 (80, 88) and V2 (0xD0, 0xD8), and the samples' level 64 (0xC0 for V2). */
        private val VAULT_LEVELS = setOf(64, 0xC0, 80, 88, 0xD0, 0xD8)

        /** Reads wpkh(KEY) and wsh(sortedmulti(m,KEY,...)), with or without "#checksum" (checked when present). */
        fun parse(s: String): Descriptor? {
            var t = s.trim()
            val hash = t.indexOf('#')
            if (hash >= 0) {
                val body = t.substring(0, hash)
                val sum = t.substring(hash + 1)
                if (checksum(body) != sum) return null
                t = body
            }
            t = t.replace(" ", "")
            if (t.startsWith("fvpl(") && t.endsWith(")")) {
                val raw = runCatching { t.substring(5, t.length - 1).unhex() }.getOrNull() ?: return null
                val lock = runCatching { VaultLock.read(raw, VAULT_LEVELS) }.getOrNull() ?: return null
                return Descriptor(Kind.Vault, emptyList(), vault = lock)
            }
            if (t.startsWith("fvab(") && t.endsWith(")")) {
                val raw = runCatching { t.substring(5, t.length - 1).unhex() }.getOrNull() ?: return null
                val set = runCatching { AddressSet.fvab(raw) }.getOrNull() ?: return null
                return Descriptor(Kind.AddressOnly, emptyList(), addresses = set)
            }
            if (t.startsWith("wpkh(") && t.endsWith(")")) {
                val k = DescriptorKey.parse(t.substring(5, t.length - 1)) ?: return null
                return Descriptor(Kind.Wpkh, listOf(k))
            }
            if (t.startsWith("wsh(sortedmulti(") && t.endsWith("))")) {
                val inner = t.substring(16, t.length - 2).split(",")
                if (inner.size < 2) return null
                val m = inner[0].toIntOrNull() ?: return null
                val ks = inner.drop(1).mapNotNull { DescriptorKey.parse(it) }
                if (ks.size != inner.size - 1 || m !in 1..ks.size || ks.size > 15) return null
                if (ks.map { it.key.network }.toSet().size != 1) return null
                if (ks.map { it.key.publicKey.hex() }.toSet().size != ks.size) return null
                return Descriptor(Kind.WshSortedMulti(m), ks)
            }
            return null
        }

        private fun lexCompare(a: ByteArray, b: ByteArray): Int {
            val n = minOf(a.size, b.size)
            for (i in 0 until n) {
                val d = (a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF)
                if (d != 0) return d
            }
            return a.size - b.size
        }

        // MARK: The checksum (BIP-380)

        private val inputCharset = "0123456789()[],'/*abcdefgh@:\$%{}IJKLMNOPQRSTUVWXYZ&+-.;<=>?!^_|~ijklmnopqrstuvwxyzABCDEFGH`#\"\\ "
        private val checksumCharset = "qpzry9x8gf2tvdw0s3jn54khce6mua7l"

        private fun descPolymod(c: Long, v: Long): Long {
            val c0 = c ushr 35
            var r = ((c and 0x7ffffffffL) shl 5) xor v
            if (c0 and 1L != 0L) r = r xor 0xf5dee51989L
            if (c0 and 2L != 0L) r = r xor 0xa9fdca3312L
            if (c0 and 4L != 0L) r = r xor 0x1bab10e32dL
            if (c0 and 8L != 0L) r = r xor 0x3706b1677aL
            if (c0 and 16L != 0L) r = r xor 0x644d626ffdL
            return r
        }

        fun checksum(s: String): String? {
            var c = 1L; var cls = 0L; var clscount = 0
            for (ch in s) {
                val pos = inputCharset.indexOf(ch)
                if (pos < 0) return null
                c = descPolymod(c, (pos and 31).toLong())
                cls = cls * 3 + (pos shr 5).toLong()
                clscount += 1
                if (clscount == 3) { c = descPolymod(c, cls); cls = 0; clscount = 0 }
            }
            if (clscount > 0) c = descPolymod(c, cls)
            repeat(8) { c = descPolymod(c, 0L) }
            c = c xor 1L
            return String(CharArray(8) { checksumCharset[((c ushr (5 * (7 - it))) and 31L).toInt()] })
        }
    }
}

/** Output scripts and the addresses that stand for them. Twin of iOS `Script`. */
object Script {
    fun address(spk: ByteArray, net: BitcoinNetwork): String? {
        val b = spk.map { it.toInt() and 0xFF }
        if (b.size == 22 && b[0] == 0 && b[1] == 20) return Bech32.address(net.hrp, 0, spk.copyOfRange(2, spk.size))
        if (b.size == 34 && b[0] == 0 && b[1] == 32) return Bech32.address(net.hrp, 0, spk.copyOfRange(2, spk.size))
        if (b.size == 34 && b[0] == 0x51 && b[1] == 32) return Bech32.address(net.hrp, 1, spk.copyOfRange(2, spk.size))
        if (b.size == 25 && b[0] == 0x76 && b[1] == 0xA9 && b[2] == 20 && b[23] == 0x88 && b[24] == 0xAC)
            return Base58.checkEncode(bytesOf(net.p2pkh) + spk.copyOfRange(3, 23))
        if (b.size == 23 && b[0] == 0xA9 && b[1] == 20 && b[22] == 0x87)
            return Base58.checkEncode(bytesOf(net.p2sh) + spk.copyOfRange(2, 22))
        return null
    }

    /** The output script an address pays to, on this network; null when it is not an address of this network. */
    fun scriptPubKey(address: String, net: BitcoinNetwork): ByteArray? {
        val s = address.trim()
        Bech32.decodeAddress(net.hrp, s)?.let { (v, prog) ->
            return bytesOf(if (v == 0) 0x00 else 0x50 + v, prog.size) + prog
        }
        val d = Base58.checkDecode(s) ?: return null
        if (d.size != 21) return null
        val h = d.copyOfRange(1, d.size)
        val ver = d[0].toInt() and 0xFF
        if (ver == net.p2pkh) return bytesOf(0x76, 0xA9, 20) + h + bytesOf(0x88, 0xAC)
        if (ver == net.p2sh) return bytesOf(0xA9, 20) + h + bytesOf(0x87)
        return null
    }

    /** The Electrum server's name for a script: sha256 of it, byte-reversed, as hex. */
    fun electrumHash(spk: ByteArray): String = BtcHash.sha256(spk).reversedArray().hex()
}
