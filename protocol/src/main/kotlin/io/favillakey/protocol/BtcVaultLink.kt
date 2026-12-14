// BtcVaultLink.kt - a vault's search handed to the owner's computer over Nostr
// (firmware issue #120, the KEY's docs/PQSB_SPLIT.md 4.7). Twin of favilla-ios
// BitcoinCore/Sources/FavillaBitcoin/VaultLink.swift.
//
// The phone has its own random Nostr key for this and nothing else. A message
// is a kind 8333 rumor, sealed (kind 13) and gift-wrapped (kind 1059) to the
// other side's key (NIP-59, NIP-44 v2). Nothing that arrives is trusted: an
// answer still goes through VaultSpend.taking(searchAnswer). The link key signs
// and decrypts with plain arithmetic, not constant time: accepted for this key
// only, which guards a search job (public numbers) and status lines, never money.
package io.favillakey.protocol

import java.security.SecureRandom
import java.util.Base64

// MARK: - BIP-340 (Schnorr signatures) and the shared point

object SchnorrEC {
    private fun tagged(tag: String, d: ByteArray): ByteArray {
        val t = BtcHash.sha256(tag.toByteArray(Charsets.UTF_8))
        return BtcHash.sha256(t + t + d)
    }

    private fun scalar(secret: ByteArray): U256? {
        val d = U256.be(secret) ?: return null
        return if (!d.isZero && U256.less(d, Secp256k1.n)) d else null
    }

    /** The x-only public key (32 bytes) of a secret key. */
    fun xonly(secret: ByteArray): ByteArray? {
        val d = scalar(secret) ?: return null
        val pt = Secp256k1.Point.g.multiplied(d).affine ?: return null
        return pt.first.be
    }

    /** A BIP-340 signature (64 bytes) over a message, checked before it is returned. */
    fun schnorrSign(secret: ByteArray, message: ByteArray, aux: ByteArray): ByteArray? {
        if (aux.size != 32) return null
        val d0 = scalar(secret) ?: return null
        val pt = Secp256k1.Point.g.multiplied(d0).affine ?: return null
        val px = pt.first.be
        val d = if (pt.second.isOdd) Secp256k1.N.neg(d0) else d0
        val mask = tagged("BIP0340/aux", aux); val db = d.be
        val t = ByteArray(32) { (db[it].toInt() xor mask[it].toInt()).toByte() }
        val kRaw = U256.be(tagged("BIP0340/nonce", t + px + message)) ?: return null
        val k0 = Secp256k1.N.reduce(kRaw)
        if (k0.isZero) return null
        val rp = Secp256k1.Point.g.multiplied(k0).affine ?: return null
        val k = if (rp.second.isOdd) Secp256k1.N.neg(k0) else k0
        val rx = rp.first.be
        val eRaw = U256.be(tagged("BIP0340/challenge", rx + px + message)) ?: return null
        val e = Secp256k1.N.reduce(eRaw)
        val s = Secp256k1.N.add(k, Secp256k1.N.mul(e, d))
        val sig = rx + s.be
        return if (schnorrVerify(px, message, sig)) sig else null
    }

    /** Check a BIP-340 signature against an x-only public key. */
    fun schnorrVerify(pub: ByteArray, message: ByteArray, sig: ByteArray): Boolean {
        if (pub.size != 32 || sig.size != 64) return false
        val key = Secp256k1.point(byteArrayOf(2) + pub) ?: return false
        val rBytes = sig.copyOfRange(0, 32); val sBytes = sig.copyOfRange(32, 64)
        val r = U256.be(rBytes) ?: return false
        val s = U256.be(sBytes) ?: return false
        if (!U256.less(r, Secp256k1.p) || !U256.less(s, Secp256k1.n)) return false
        val eRaw = U256.be(tagged("BIP0340/challenge", rBytes + pub + message)) ?: return false
        val e = Secp256k1.N.reduce(eRaw)
        val sum = Secp256k1.Point.g.multiplied(s).adding(key.multiplied(Secp256k1.N.neg(e)))
        val pt = sum.affine ?: return false
        return !pt.second.isOdd && pt.first == r
    }

    /** The x coordinate of secret * the point of an x-only public key (what NIP-44 starts from). */
    fun sharedX(secret: ByteArray, pub: ByteArray): ByteArray? {
        if (pub.size != 32) return null
        val d = scalar(secret) ?: return null
        val key = Secp256k1.point(byteArrayOf(2) + pub) ?: return null
        val pt = key.multiplied(d).affine ?: return null
        return pt.first.be
    }
}

// MARK: - NIP-44 version 2

object Nip44 {
    sealed class Problem : Exception() {
        object Key : Problem(); object Length : Problem(); object Payload : Problem()
        object Version : Problem(); object Mac : Problem(); object Padding : Problem()
    }

    /** The key two parties share: HKDF-extract of the shared point's x with the salt "nip44-v2". */
    fun conversationKey(secret: ByteArray, pub: ByteArray): ByteArray? {
        val x = SchnorrEC.sharedX(secret, pub) ?: return null
        return hmac("nip44-v2".toByteArray(Charsets.UTF_8), x)
    }

    /** HKDF-expand of the conversation key with the message's nonce: the cipher key, its nonce, the MAC key. */
    fun messageKeys(conversationKey: ByteArray, nonce: ByteArray): Triple<ByteArray, ByteArray, ByteArray>? {
        if (conversationKey.size != 32 || nonce.size != 32) return null
        var out = ByteArray(0); var block = ByteArray(0)
        var count = 1
        while (out.size < 76) { block = hmac(conversationKey, block + nonce + byteArrayOf(count.toByte())); out += block; count += 1 }
        return Triple(out.copyOfRange(0, 32), out.copyOfRange(32, 44), out.copyOfRange(44, 76))
    }

    /** The length a message of this many bytes is padded to. */
    fun paddedLength(len: Int): Int {
        if (len <= 32) return 32
        var next = 1
        while (next < len) next = next shl 1
        val chunk = if (next <= 256) 32 else next / 8
        return chunk * ((len - 1) / chunk + 1)
    }

    private fun rotl(v: UInt, c: Int): UInt = (v shl c) or (v shr (32 - c))
    private fun quarter(x: UIntArray, a: Int, b: Int, c: Int, d: Int) {
        x[a] += x[b]; x[d] = rotl(x[d] xor x[a], 16)
        x[c] += x[d]; x[b] = rotl(x[b] xor x[c], 12)
        x[a] += x[b]; x[d] = rotl(x[d] xor x[a], 8)
        x[c] += x[d]; x[b] = rotl(x[b] xor x[c], 7)
    }
    private fun word(b: ByteArray, i: Int): UInt =
        (b.u8(i).toUInt()) or (b.u8(i + 1).toUInt() shl 8) or (b.u8(i + 2).toUInt() shl 16) or (b.u8(i + 3).toUInt() shl 24)

    /** ChaCha20 (RFC 8439: a 32-byte key, a 12-byte nonce, the counter from 0) over the input. */
    fun chacha20(key: ByteArray, nonce: ByteArray, input: ByteArray): ByteArray {
        if (key.size != 32 || nonce.size != 12) return ByteArray(0)
        val state = UIntArray(16)
        state[0] = 0x61707865u; state[1] = 0x3320646eu; state[2] = 0x79622d32u; state[3] = 0x6b206574u
        for (i in 0 until 8) state[4 + i] = word(key, 4 * i)
        for (i in 0 until 3) state[13 + i] = word(nonce, 4 * i)
        val out = ByteArray(input.size)
        var at = 0
        while (at < input.size) {
            val x = state.copyOf()
            repeat(10) {
                quarter(x, 0, 4, 8, 12); quarter(x, 1, 5, 9, 13); quarter(x, 2, 6, 10, 14); quarter(x, 3, 7, 11, 15)
                quarter(x, 0, 5, 10, 15); quarter(x, 1, 6, 11, 12); quarter(x, 2, 7, 8, 13); quarter(x, 3, 4, 9, 14)
            }
            val end = minOf(input.size, at + 64)
            for (j in at until end) {
                val n = j - at
                val v = x[n / 4] + state[n / 4]
                val ks = ((v shr (8 * (n % 4))) and 0xffu).toInt()
                out[j] = (input.u8(j) xor ks).toByte()
            }
            at += 64
            state[12] += 1u
        }
        return out
    }

    /** Encrypt with a given 32-byte nonce (random in use; fixed in the tests). The payload is base64. */
    fun encrypt(plaintext: String, conversationKey: ByteArray, nonce: ByteArray): String {
        val text = plaintext.toByteArray(Charsets.UTF_8)
        if (text.isEmpty() || text.size > 65535) throw Problem.Length
        val keys = messageKeys(conversationKey, nonce) ?: throw Problem.Key
        var padded = byteArrayOf((text.size shr 8).toByte(), (text.size and 0xff).toByte()) + text
        padded += ByteArray(paddedLength(text.size) - text.size)
        val cipher = chacha20(keys.first, keys.second, padded)
        val mac = hmac(keys.third, nonce + cipher)
        return Base64.getEncoder().encodeToString(byteArrayOf(2) + nonce + cipher + mac)
    }

    /** Decrypt a payload: the version, the MAC (compared in constant time) and the padding all have to hold. */
    fun decrypt(payload: String, conversationKey: ByteArray): String {
        val size = payload.toByteArray(Charsets.UTF_8).size
        if (size == 0 || payload.startsWith("#")) throw Problem.Version
        if (size < 132 || size > 87472) throw Problem.Payload
        val raw = runCatching { Base64.getDecoder().decode(payload) }.getOrNull() ?: throw Problem.Payload
        if (raw.size < 99 || raw.size > 65603) throw Problem.Payload
        if (raw.u8(0) != 2) throw Problem.Version
        val nonce = raw.copyOfRange(1, 33); val cipher = raw.copyOfRange(33, raw.size - 32); val mac = raw.copyOfRange(raw.size - 32, raw.size)
        val keys = messageKeys(conversationKey, nonce) ?: throw Problem.Key
        if (!constantTimeEqual(hmac(keys.third, nonce + cipher), mac)) throw Problem.Mac
        val padded = chacha20(keys.first, keys.second, cipher)
        if (padded.size < 2) throw Problem.Padding
        val len = (padded.u8(0) shl 8) or padded.u8(1)
        if (len <= 0 || padded.size != 2 + paddedLength(len)) throw Problem.Padding
        return String(padded.copyOfRange(2, 2 + len), Charsets.UTF_8)
    }
}

// MARK: - Nostr events

/** A Nostr event (NIP-01). A rumor is one with no signature. */
class LinkEvent private constructor(
    var id: String,
    val pubkey: String,           // 64 hex, x-only
    val createdAt: Int,
    val kind: Int,
    val tags: List<List<String>>,
    val content: String,
    var sig: String?,
) {
    val json: String
        get() {
            var s = "{\"id\":" + quote(id) + ",\"pubkey\":" + quote(pubkey) + ",\"created_at\":" + createdAt
            s += ",\"kind\":" + kind + ",\"tags\":" + tagsJSON(tags) + ",\"content\":" + quote(content)
            sig?.let { s += ",\"sig\":" + quote(it) }
            return "$s}"
        }

    val idHolds: Boolean get() = id == hash(pubkey, createdAt, kind, tags, content)
    val signatureHolds: Boolean
        get() {
            if (!idHolds) return false
            val s = sig?.let { runCatching { it.unhex() }.getOrNull() } ?: return false
            val pub = runCatching { pubkey.unhex() }.getOrNull() ?: return false
            val h = runCatching { id.unhex() }.getOrNull() ?: return false
            return SchnorrEC.schnorrVerify(pub, h, s)
        }

    companion object {
        /** A string as JSON writes it (the escapes NIP-01 names; everything else as it is). */
        fun quote(s: String): String {
            val out = StringBuilder("\"")
            for (ch in s) {
                when (ch.code) {
                    0x22 -> out.append("\\\""); 0x5c -> out.append("\\\\"); 0x08 -> out.append("\\b")
                    0x09 -> out.append("\\t"); 0x0a -> out.append("\\n"); 0x0c -> out.append("\\f"); 0x0d -> out.append("\\r")
                    in 0 until 0x20 -> out.append("\\u%04x".format(ch.code))
                    else -> out.append(ch)
                }
            }
            return out.append("\"").toString()
        }
        fun tagsJSON(tags: List<List<String>>): String =
            "[" + tags.joinToString(",") { "[" + it.joinToString(",") { s -> quote(s) } + "]" } + "]"

        /** The event's id: SHA-256 of [0, pubkey, created_at, kind, tags, content] as NIP-01 writes it. */
        fun hash(pubkey: String, createdAt: Int, kind: Int, tags: List<List<String>>, content: String): String {
            val s = "[0," + quote(pubkey) + "," + createdAt + "," + kind + "," + tagsJSON(tags) + "," + quote(content) + "]"
            return BtcHash.sha256(s.toByteArray(Charsets.UTF_8)).hex()
        }

        /** An unsigned event (a rumor) with its id. */
        fun rumor(pubkey: String, createdAt: Int, kind: Int, tags: List<List<String>>, content: String): LinkEvent =
            LinkEvent(hash(pubkey, createdAt, kind, tags, content), pubkey, createdAt, kind, tags, content, null)

        /** A signed event. */
        fun signed(secret: ByteArray, createdAt: Int, kind: Int, tags: List<List<String>>, content: String, aux: ByteArray): LinkEvent? {
            val pub = SchnorrEC.xonly(secret) ?: return null
            val ev = rumor(pub.hex(), createdAt, kind, tags, content)
            val h = runCatching { ev.id.unhex() }.getOrNull() ?: return null
            val s = SchnorrEC.schnorrSign(secret, h, aux) ?: return null
            ev.sig = s.hex()
            return ev
        }

        fun fromJson(text: String): LinkEvent? = MiniJson.obj(text)?.let { fromMap(it) }

        @Suppress("UNCHECKED_CAST")
        fun fromMap(d: Map<String, Any?>): LinkEvent? {
            val pubkey = d["pubkey"] as? String ?: return null
            val createdAt = (d["created_at"] as? Double)?.toInt() ?: return null
            val kind = (d["kind"] as? Double)?.toInt() ?: return null
            val content = d["content"] as? String ?: return null
            val tagsRaw = d["tags"] as? List<*> ?: return null
            val tags = tagsRaw.map { row -> (row as? List<*> ?: return null).map { it as? String ?: return null } }
            return LinkEvent((d["id"] as? String ?: "").lowercase(), pubkey.lowercase(), createdAt, kind, tags, content, d["sig"] as? String)
        }
    }
}

// MARK: - The gift wrap (NIP-59)

object GiftWrap {
    const val sealKind = 13; const val wrapKind = 1059
    private const val twoDays = 2 * 24 * 60 * 60
    private val rng = SecureRandom()

    /** Random bytes from the system. */
    fun systemRandom(count: Int): ByteArray = ByteArray(count).also { rng.nextBytes(it) }

    /** A time up to two days back, as NIP-59 asks of seals and wraps. */
    private fun blurred(now: Int, random: (Int) -> ByteArray): Int {
        val r = random(4)
        val v = (r.u8(0) shl 24) or (r.u8(1) shl 16) or (r.u8(2) shl 8) or r.u8(3)
        return now - v % twoDays
    }

    /** A fresh secret key from random bytes. */
    private fun freshSecret(random: (Int) -> ByteArray): ByteArray? {
        repeat(8) { val s = random(32); if (SchnorrEC.xonly(s) != null) return s }
        return null
    }

    /** A rumor of this kind and content from `secret`, sealed and wrapped to `to` (x-only, 32 bytes). */
    fun wrap(kind: Int, content: String, tags: List<List<String>>, secret: ByteArray, to: ByteArray, now: Int,
             random: (Int) -> ByteArray = ::systemRandom): LinkEvent? {
        val me = SchnorrEC.xonly(secret) ?: return null
        val mine = Nip44.conversationKey(secret, to) ?: return null
        val once = freshSecret(random) ?: return null
        val theirs = Nip44.conversationKey(once, to) ?: return null
        val rumor = LinkEvent.rumor(me.hex(), now, kind, tags, content)
        val sealed = runCatching { Nip44.encrypt(rumor.json, mine, random(32)) }.getOrNull() ?: return null
        val seal = LinkEvent.signed(secret, blurred(now, random), sealKind, emptyList(), sealed, random(32)) ?: return null
        val wrapped = runCatching { Nip44.encrypt(seal.json, theirs, random(32)) }.getOrNull() ?: return null
        return LinkEvent.signed(once, blurred(now, random), wrapKind, listOf(listOf("p", to.hex())), wrapped, random(32))
    }

    /** A wrap opened with `secret`: the rumor inside and who sealed it. Null unless the seal's signature holds, it
     *  decrypts with that key, and the rumor names the same key. */
    fun unwrap(wrap: LinkEvent, secret: ByteArray): Pair<String, LinkEvent>? {
        if (wrap.kind != wrapKind) return null
        val outer = runCatching { wrap.pubkey.unhex() }.getOrNull() ?: return null
        val k1 = Nip44.conversationKey(secret, outer) ?: return null
        val sealText = runCatching { Nip44.decrypt(wrap.content, k1) }.getOrNull() ?: return null
        val seal = LinkEvent.fromJson(sealText) ?: return null
        if (seal.kind != sealKind || !seal.signatureHolds) return null
        val from = runCatching { seal.pubkey.unhex() }.getOrNull() ?: return null
        val k2 = Nip44.conversationKey(secret, from) ?: return null
        val rumorText = runCatching { Nip44.decrypt(seal.content, k2) }.getOrNull() ?: return null
        val rumor = LinkEvent.fromJson(rumorText) ?: return null
        if (rumor.pubkey != seal.pubkey) return null
        rumor.id = LinkEvent.hash(rumor.pubkey, rumor.createdAt, rumor.kind, rumor.tags, rumor.content)
        return seal.pubkey to rumor
    }
}

// MARK: - The messages between the phone and the computer

object VaultLink {
    const val kind = 8333
    val tags = listOf(listOf("t", "favilla-vault-search"))
    val defaultRelays = listOf("wss://nos.lol", "wss://relay.damus.io", "wss://relay.primal.net")

    private const val charset = "qpzry9x8gf2tvdw0s3jn54khce6mua7l"
    private val gen = intArrayOf(0x3b6a57b2, 0x26508e6d, 0x1ea119fa, 0x3d4233dd, 0x2a1462b3)
    private fun polymod(v: IntArray): Int {
        var chk = 1
        for (x in v) { val top = chk ushr 25; chk = ((chk and 0x1ffffff) shl 5) xor x; for (i in 0 until 5) if ((top ushr i) and 1 == 1) chk = chk xor gen[i] }
        return chk
    }
    private fun hrpExpand(hrp: String): IntArray = (hrp.map { it.code ushr 5 } + 0 + hrp.map { it.code and 31 }).toIntArray()
    private fun convert(data: IntArray, from: Int, to: Int, pad: Boolean): IntArray? {
        var acc = 0; var bits = 0; val out = ArrayList<Int>(); val maxv = (1 shl to) - 1
        for (v in data) {
            if (v shr from != 0) return null
            acc = (acc shl from) or v; bits += from
            while (bits >= to) { bits -= to; out.add((acc shr bits) and maxv) }
        }
        if (pad) { if (bits > 0) out.add((acc shl (to - bits)) and maxv) }
        else if (bits >= from || ((acc shl (to - bits)) and maxv) != 0) return null
        return out.toIntArray()
    }

    /** A key as an npub (NIP-19: Bech32 of the 32 bytes). */
    fun npub(pub: ByteArray): String {
        val five = convert(IntArray(pub.size) { pub.u8(it) }, 8, 5, true) ?: return ""
        val pm = polymod(hrpExpand("npub") + five + intArrayOf(0, 0, 0, 0, 0, 0)) xor 1
        val chk = IntArray(6) { (pm ushr (5 * (5 - it))) and 31 }
        return "npub1" + (five + chk).map { charset[it] }.joinToString("")
    }
    /** "npub1abcdefg...uvwxyz", as the vault page shortens it. */
    fun short(pub: ByteArray): String { val n = npub(pub); return n.take(12) + "..." + n.takeLast(6) }

    /** A link code read: "nostr:npub1...", a bare npub, or 64 hex. Null unless it is a key on the curve. */
    fun parse(code: String): ByteArray? {
        var s = code.trim()
        if (s.lowercase().startsWith("nostr:")) s = s.substring(6)
        if (s != s.lowercase() && s != s.uppercase()) return null
        s = s.lowercase()
        var key: ByteArray? = null
        if (s.startsWith("npub1")) {
            val data = ArrayList<Int>()
            for (c in s.substring(5)) { val i = charset.indexOf(c); if (i < 0) return null; data.add(i) }
            if (data.size != 58 || polymod(hrpExpand("npub") + data.toIntArray()) != 1) return null
            val bytes = convert(data.subList(0, 52).toIntArray(), 5, 8, false) ?: return null
            key = ByteArray(bytes.size) { bytes[it].toByte() }
        } else if (s.length == 64) key = runCatching { s.unhex() }.getOrNull()
        val k = key ?: return null
        if (k.size != 32 || !Secp256k1.isValidPublicKey(byteArrayOf(2) + k)) return null
        return k
    }

    /** A fresh job id: 16 hex. */
    fun newId(random: (Int) -> ByteArray = GiftWrap::systemRandom): String = random(8).hex()

    /** The job message's content. */
    fun jobContent(id: String, job: ByteArray): String =
        "{\"type\":\"job\",\"v\":1,\"id\":" + LinkEvent.quote(id) + ",\"job\":" + LinkEvent.quote(job.hex()) + "}"

    /** The job, wrapped for the computer. */
    fun jobWrap(id: String, job: ByteArray, secret: ByteArray, computer: ByteArray, now: Int, random: (Int) -> ByteArray = GiftWrap::systemRandom): LinkEvent? =
        GiftWrap.wrap(kind, jobContent(id, job), tags, secret, computer, now, random)

    /** What the phone asks a relay for: wraps to its key. Wraps carry times up to two days back. */
    fun filter(pub: ByteArray, now: Int): String =
        "{\"kinds\":[1059],\"#p\":[" + LinkEvent.quote(pub.hex()) + "],\"since\":" + (now - 2 * 86400 - 3600) + "}"

    sealed class Message {
        data class Status(val text: String) : Message()
        data class Error(val text: String) : Message()
        data class Answer(val bytes: ByteArray) : Message()
    }

    /** A wrap that arrived, for the phone: a message only if it opens with the phone's key, was sealed by the linked
     *  computer, is a kind 8333 rumor, and is for the job that was sent. Anything else is null and ignored. */
    fun take(wrap: LinkEvent, secret: ByteArray, computer: ByteArray, id: String): Pair<Message, String>? {
        val got = GiftWrap.unwrap(wrap, secret) ?: return null
        if (got.first != computer.hex() || got.second.kind != kind) return null
        val o = MiniJson.obj(got.second.content) ?: return null
        val type = o["type"] as? String ?: return null
        if (o["id"] as? String != id) return null
        return when (type) {
            "status" -> (o["text"] as? String)?.let { Message.Status(it.take(240)) to got.second.id }
            "error" -> (o["text"] as? String)?.let { Message.Error(it.take(240)) to got.second.id }
            "answer" -> (o["ans"] as? String)?.let { runCatching { it.unhex() }.getOrNull() }?.let { Message.Answer(it) to got.second.id }
            else -> null
        }
    }
}
