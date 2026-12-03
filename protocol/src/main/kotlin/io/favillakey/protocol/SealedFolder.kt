// SealedFolder.kt - the sealed folder's bytes: files kept encrypted in the app,
// opened by a challenge to the KEY instead of a key the phone keeps (the
// owner's rulings, 3 Dec 2026; firmware issue #111). The twin of
// Shared/SealedFolder.swift in the iPhone app, with the same vectors, so a
// file sealed by one app is a file the other reads.
//
// The folder key is kept only wrapped: AES-GCM under a key made from the KEY's
// answer to a random challenge kept beside it. Each file is sealed under a key
// made from the folder key and the file's id, in 64 KB chunks, with its name
// sealed in the first 1 KB.
//
// The Android app has no folder pages yet (PARITY.md); this is the part that
// needs no phone.
package io.favillakey.protocol

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

object SealedFolder {
    // ---- the KEY's bytes (KEY 11ic with G0 v28; protocol doc, "The sealed folder")

    const val C_OPEN = 0x5A       // [n][challenge 32 x n], n 1 or 2 -> 0xB1 [status]
    const val C_RESULT = 0x5B     // none -> R_RESULT
    const val R_RESULT = 0xC7     // encrypted: [state], and when done [n][answer 32 x n]

    fun openBody(challenges: List<ByteArray>): ByteArray? {
        if (challenges.size !in 1..2 || challenges.any { it.size != 32 }) return null
        return challenges.fold(byteArrayOf(challenges.size.toByte())) { a, c -> a + c }
    }

    sealed class Outcome {
        object Asking : Outcome()
        class Done(val answers: List<ByteArray>) : Outcome()
        object Refused : Outcome()
        object TimedOut : Outcome()
        object Nothing : Outcome()
    }

    /** null: not a whole FOLDER_RESULT. */
    fun parseResult(b: ByteArray): Outcome? {
        if (b.isEmpty()) return null
        return when (b[0].toInt() and 0xFF) {
            0x00 -> if (b.size == 1) Outcome.Asking else null
            0x01 -> {
                if (b.size < 2) return null
                val n = b[1].toInt() and 0xFF
                if (n !in 1..2 || b.size != 2 + 32 * n) return null
                Outcome.Done(List(n) { b.copyOfRange(2 + 32 * it, 34 + 32 * it) })
            }
            0x02 -> if (b.size == 1) Outcome.Refused else null
            0x03 -> if (b.size == 1) Outcome.TimedOut else null
            0x04 -> if (b.size == 1) Outcome.Nothing else null
            else -> null
        }
    }

    fun openStatusText(st: Int): String = when (st) {
        0x04 -> "The KEY is not in VAULT, or its signer chip needs the newer firmware (G0 v28). Restart the KEY and choose VAULT, then open the folder again."
        0x05 -> "Your KEY is locked. Enter the VAULT PIN on the KEY, then open the folder again."
        0x06 -> "The KEY is busy with another question or an import. Finish that on the KEY, then try again."
        0x07 -> "The KEY did not take the request. The sealed folder needs newer KEY firmware."
        else -> "The KEY refused (status 0x%02X).".format(st)
    }

    // ---- the pieces

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(data)

    /** HKDF-SHA256 (RFC 5869), 32 bytes out. */
    private fun derive(secret: ByteArray, salt: ByteArray, label: String): ByteArray =
        hmac(hmac(salt, secret), label.toByteArray() + byteArrayOf(1))

    private fun gcm(mode: Int, key: ByteArray, nonce: ByteArray, aad: ByteArray, data: ByteArray): ByteArray? = try {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        c.updateAAD(aad)
        c.doFinal(data)
    } catch (e: Exception) {
        null
    }

    private fun random(n: Int) = ByteArray(n).also { java.security.SecureRandom().nextBytes(it) }
    fun newChallenge(): ByteArray = random(32)
    fun newFileId(): ByteArray = random(16)

    // ---- by QR code (the owner, 3 Dec 2026: the folder opens over Bluetooth or by QR)
    //
    // The phone shows  FVFOLDER1:<hex of [n][challenge 32 x n][phone key 65]>
    // the KEY scans it, asks for ENTER, and shows
    //                  FVFOLDERA1:<hex of [KEY key 65][nonce 12][sealed answers 32 x n][tag 16]>
    // Both keys are P-256 points made for this one exchange. The answers are sealed with
    // AES-256-GCM under HKDF-SHA256(the shared x, salt: phone key || KEY key,
    // "FAVILLA-FOLDER-QR-v1"), the whole request authenticated.

    const val QR_ASK_PREFIX = "FVFOLDER1:"
    const val QR_ANSWER_PREFIX = "FVFOLDERA1:"

    /** key: this exchange's private key, kept only while the code is on the screen. */
    class QrAsk(val key: java.security.PrivateKey, val request: ByteArray) {
        val text: String get() = QR_ASK_PREFIX + request.hex().uppercase()
    }

    private fun unhexOrNull(s: String): ByteArray? =
        if (s.length % 2 != 0 || s.any { it !in '0'..'9' && it !in 'a'..'f' && it !in 'A'..'F' }) null else s.unhex()

    /** The code the phone shows. `pair` (private key, its 65-byte point) is for the tests only. */
    fun qrAsk(challenges: List<ByteArray>, pair: Pair<java.security.PrivateKey, ByteArray> = P256.generate()): QrAsk? {
        val body = openBody(challenges) ?: return null
        return QrAsk(pair.first, body + pair.second)
    }

    /** The answers in the code the KEY shows; null when it is not an answer to this request. */
    fun qrOpen(text: String, ask: QrAsk): List<ByteArray>? {
        val t = text.trim()
        if (!t.uppercase().startsWith(QR_ANSWER_PREFIX)) return null
        val b = unhexOrNull(t.substring(QR_ANSWER_PREFIX.length)) ?: return null
        val n = ask.request[0].toInt() and 0xFF
        if (b.size != 65 + 12 + 32 * n + TAG_SIZE) return null
        val keyKey = b.copyOfRange(0, 65)
        val appKey = ask.request.copyOfRange(ask.request.size - 65, ask.request.size)
        val shared = try { P256.shared(ask.key, P256.publicKey(keyKey)) } catch (e: Exception) { return null }
        val k = derive(shared, appKey + keyKey, "FAVILLA-FOLDER-QR-v1")
        val plain = gcm(Cipher.DECRYPT_MODE, k, b.copyOfRange(65, 77), ask.request, b.copyOfRange(77, b.size)) ?: return null
        if (plain.size != 32 * n) return null
        return List(n) { plain.copyOfRange(32 * it, 32 * it + 32) }
    }

    /** What the KEY does with a scanned request (here for the tests and the sample run). */
    fun qrAnswer(askText: String, pair: Pair<java.security.PrivateKey, ByteArray> = P256.generate(), nonce: ByteArray = random(12), answer: (ByteArray) -> ByteArray): String? {
        val t = askText.trim()
        if (!t.uppercase().startsWith(QR_ASK_PREFIX)) return null
        val req = unhexOrNull(t.substring(QR_ASK_PREFIX.length)) ?: return null
        if (req.isEmpty()) return null
        val n = req[0].toInt() and 0xFF
        if (n !in 1..2 || req.size != 1 + 32 * n + 65) return null
        val appKey = req.copyOfRange(req.size - 65, req.size)
        val shared = try { P256.shared(pair.first, P256.publicKey(appKey)) } catch (e: Exception) { return null }
        val k = derive(shared, appKey + pair.second, "FAVILLA-FOLDER-QR-v1")
        var plain = ByteArray(0)
        for (i in 0 until n) plain += answer(req.copyOfRange(1 + 32 * i, 33 + 32 * i))
        if (plain.size != 32 * n) return null
        val box = gcm(Cipher.ENCRYPT_MODE, k, nonce, req, plain) ?: return null
        return QR_ANSWER_PREFIX + (pair.second + nonce + box).hex().uppercase()
    }

    // ---- the folder key, wrapped

    /** wrap: nonce 12, the sealed key 32, tag 16. */
    class Wrap(val challenge: ByteArray, val wrap: ByteArray)

    /** The folder key under the KEY's answer to this challenge. `nonce` is for the tests only. */
    fun seal(key: ByteArray, challenge: ByteArray, answer: ByteArray, nonce: ByteArray = random(12)): Wrap? {
        if (key.size != 32 || challenge.size != 32 || answer.size != 32 || nonce.size != 12) return null
        val box = gcm(Cipher.ENCRYPT_MODE, derive(answer, challenge, "FAVILLA-FOLDER-WRAP-v1"), nonce, challenge, key) ?: return null
        return Wrap(challenge, nonce + box)
    }

    /** null when the answer does not open the wrap: another KEY, or this KEY set up again. */
    fun open(w: Wrap, answer: ByteArray): ByteArray? {
        if (w.challenge.size != 32 || answer.size != 32 || w.wrap.size != 60) return null
        return gcm(Cipher.DECRYPT_MODE, derive(answer, w.challenge, "FAVILLA-FOLDER-WRAP-v1"), w.wrap.copyOfRange(0, 12), w.challenge, w.wrap.copyOfRange(12, 60))
    }

    // ---- one sealed file
    //
    // [ "FVF1" ][ file id 16 ][ meta length u16 BE ][ sealed meta ][ zeros to 1024 ]
    // then chunks of up to 65536 bytes, each followed by its 16-byte tag. A chunk
    // shorter than 65536 (it may be empty) is the last and says so in its nonce.
    // sealed meta: nonce 12, [0x01][size u64 BE][added u32 BE][name length u16 BE][name], tag 16.

    val MAGIC = "FVF1".toByteArray()
    const val HEADER_SIZE = 1024
    const val CHUNK_SIZE = 65536
    const val TAG_SIZE = 16

    data class Meta(val name: String, val size: Long, val added: Long)

    class Problem(val text: String) : Exception(text)

    /** A name that fits the header: at most 255 bytes, cut at a whole character. */
    fun fitName(s: String): String {
        var out = s.trim().replace("/", "-")
        if (out.isEmpty()) out = "File"
        while (out.toByteArray().size > 255) out = out.substring(0, out.offsetByCodePoints(out.length, -1))
        return out
    }

    fun fileKey(folderKey: ByteArray, fileId: ByteArray): ByteArray = derive(folderKey, fileId, "FAVILLA-FOLDER-FILE-v1")
    private fun metaKey(folderKey: ByteArray, fileId: ByteArray): ByteArray = derive(folderKey, fileId, "FAVILLA-FOLDER-META-v1")

    private fun be(v: Long, n: Int) = ByteArray(n) { (v ushr (8 * (n - 1 - it))).toByte() }

    /** The file's first 1024 bytes. `nonce` is for the tests only. */
    fun header(key: ByteArray, fileId: ByteArray, meta: Meta, nonce: ByteArray = random(12)): ByteArray? {
        if (fileId.size != 16 || nonce.size != 12) return null
        val name = fitName(meta.name).toByteArray()
        val plain = byteArrayOf(1) + be(meta.size, 8) + be(meta.added, 4) + be(name.size.toLong(), 2) + name
        val aad = MAGIC + fileId
        val box = nonce + (gcm(Cipher.ENCRYPT_MODE, metaKey(key, fileId), nonce, aad, plain) ?: return null)
        val out = aad + be(box.size.toLong(), 2) + box
        return if (out.size > HEADER_SIZE) null else out.copyOf(HEADER_SIZE)
    }

    /** null: not a sealed file, or not one this folder key opens. */
    fun readHeader(h: ByteArray, key: ByteArray): Pair<ByteArray, Meta>? {
        if (h.size < HEADER_SIZE || !h.copyOfRange(0, 4).contentEquals(MAGIC)) return null
        val fileId = h.copyOfRange(4, 20)
        val len = ((h[20].toInt() and 0xFF) shl 8) or (h[21].toInt() and 0xFF)
        if (len < 12 + TAG_SIZE || 22 + len > HEADER_SIZE) return null
        val p = gcm(Cipher.DECRYPT_MODE, metaKey(key, fileId), h.copyOfRange(22, 34), h.copyOfRange(0, 20), h.copyOfRange(34, 22 + len)) ?: return null
        if (p.size < 15 || p[0].toInt() != 1) return null
        var size = 0L
        for (i in 1..8) size = (size shl 8) or (p[i].toLong() and 0xFF)
        var added = 0L
        for (i in 9..12) added = (added shl 8) or (p[i].toLong() and 0xFF)
        val nameLen = ((p[13].toInt() and 0xFF) shl 8) or (p[14].toInt() and 0xFF)
        if (p.size != 15 + nameLen) return null
        return fileId to Meta(String(p, 15, nameLen, Charsets.UTF_8), size, added)
    }

    private fun chunkNonce(index: Long, last: Boolean) = ByteArray(7) + byteArrayOf(if (last) 1 else 0) + be(index, 4)

    fun sealChunk(plain: ByteArray, fileKey: ByteArray, fileId: ByteArray, index: Long, last: Boolean): ByteArray? {
        if (plain.size > CHUNK_SIZE || (!last && plain.size != CHUNK_SIZE)) return null
        return gcm(Cipher.ENCRYPT_MODE, fileKey, chunkNonce(index, last), fileId, plain)
    }

    fun openChunk(sealed: ByteArray, fileKey: ByteArray, fileId: ByteArray, index: Long, last: Boolean): ByteArray? {
        if (sealed.size < TAG_SIZE) return null
        return gcm(Cipher.DECRYPT_MODE, fileKey, chunkNonce(index, last), fileId, sealed)
    }

    private fun InputStream.readUpTo(n: Int): ByteArray {
        val buf = ByteArray(n)
        var got = 0
        while (got < n) {
            val r = read(buf, got, n - got)
            if (r < 0) break
            got += r
        }
        return if (got == n) buf else buf.copyOf(got)
    }

    /** Seal a stream, chunk by chunk. `size` goes in the header; the plain bytes sealed are returned. */
    fun sealStream(input: InputStream, output: OutputStream, key: ByteArray, fileId: ByteArray, name: String, size: Long, added: Long, metaNonce: ByteArray = random(12)): Long {
        output.write(header(key, fileId, Meta(name, size, added), metaNonce) ?: throw Problem("The file's name could not be sealed."))
        val fk = fileKey(key, fileId)
        var index = 0L
        var total = 0L
        while (true) {
            val part = input.readUpTo(CHUNK_SIZE)
            val last = part.size < CHUNK_SIZE
            output.write(sealChunk(part, fk, fileId, index, last) ?: throw Problem("A part of the file could not be sealed."))
            total += part.size
            if (last) return total
            index += 1
        }
    }

    /** Open a sealed stream into `output`. Throws when it is another folder's, damaged or cut short. */
    fun openStream(input: InputStream, output: OutputStream, key: ByteArray): Meta {
        val (fileId, meta) = readHeader(input.readUpTo(HEADER_SIZE), key) ?: throw Problem("This KEY's folder key does not open this file.")
        val fk = fileKey(key, fileId)
        var index = 0L
        while (true) {
            val part = input.readUpTo(CHUNK_SIZE + TAG_SIZE)
            val last = part.size < CHUNK_SIZE + TAG_SIZE
            output.write(openChunk(part, fk, fileId, index, last) ?: throw Problem("The file is damaged or was cut short."))
            if (last) return meta
            index += 1
        }
    }

    fun sealData(plain: ByteArray, key: ByteArray, fileId: ByteArray, name: String, added: Long, metaNonce: ByteArray = random(12)): ByteArray? = try {
        ByteArrayOutputStream().also { sealStream(ByteArrayInputStream(plain), it, key, fileId, name, plain.size.toLong(), added, metaNonce) }.toByteArray()
    } catch (e: Problem) {
        null
    }

    fun openData(sealed: ByteArray, key: ByteArray): Pair<Meta, ByteArray>? = try {
        val out = ByteArrayOutputStream()
        openStream(ByteArrayInputStream(sealed), out, key) to out.toByteArray()
    } catch (e: Problem) {
        null
    }

    // ---- the way in while the folder is locked (3 Dec 2026)
    //
    // A file sent to the app from another app is sealed the moment it arrives, with no
    // KEY at hand. The folder has a P-256 key of its own: the public half kept plain, the
    // private half only sealed under the folder key. An arriving file is sealed to the
    // public half (a "drop") and joins the folder at its next open:
    //   drop = [ "FVD1" ][ a key made for this file, 65 ] then a sealed file, under
    //   HKDF(the shared x, salt: that key || the folder's public key, "FAVILLA-FOLDER-DROP-v1")
    //   in the folder key's place.

    /** pub: 65 bytes, plain. sealedKey: nonce 12, the sealed scalar 32, tag 16. */
    class Inbox(val pub: ByteArray, val sealedKey: ByteArray)

    val DROP_MAGIC = "FVD1".toByteArray()
    const val DROP_PREFIX = 4 + 65

    /** A new way in for this folder. `scalar`, `pub` and `nonce` are for the tests only. */
    fun makeInbox(folderKey: ByteArray, scalar: ByteArray, pub: ByteArray, nonce: ByteArray = random(12)): Inbox? {
        val box = gcm(Cipher.ENCRYPT_MODE, derive(folderKey, pub, "FAVILLA-FOLDER-INBOX-v1"), nonce, pub, scalar) ?: return null
        return Inbox(pub, nonce + box)
    }

    /** The private half (its 32-byte scalar), with the folder open. */
    fun inboxScalar(inbox: Inbox, folderKey: ByteArray): ByteArray? {
        if (inbox.sealedKey.size != 60) return null
        return gcm(Cipher.DECRYPT_MODE, derive(folderKey, inbox.pub, "FAVILLA-FOLDER-INBOX-v1"), inbox.sealedKey.copyOfRange(0, 12), inbox.pub, inbox.sealedKey.copyOfRange(12, 60))
    }

    private fun dropSecret(mine: java.security.PrivateKey, theirs: ByteArray, fileKey: ByteArray, folderPub: ByteArray): ByteArray? = try {
        derive(P256.shared(mine, P256.publicKey(theirs)), fileKey + folderPub, "FAVILLA-FOLDER-DROP-v1")
    } catch (e: Exception) {
        null
    }

    /** For a file arriving now: the drop's first 69 bytes and the key to seal it under. `pair` is for the tests only. */
    fun dropStart(folderPub: ByteArray, pair: Pair<java.security.PrivateKey, ByteArray> = P256.generate()): Pair<ByteArray, ByteArray>? {
        if (folderPub.size != 65) return null
        val k = dropSecret(pair.first, folderPub, pair.second, folderPub) ?: return null
        return (DROP_MAGIC + pair.second) to k
    }

    /** With the folder open: the key a drop was sealed under. */
    fun dropKey(prefix: ByteArray, inboxScalar: ByteArray, folderPub: ByteArray): ByteArray? {
        if (prefix.size != DROP_PREFIX || !prefix.copyOfRange(0, 4).contentEquals(DROP_MAGIC)) return null
        val theirs = prefix.copyOfRange(4, DROP_PREFIX)
        return dropSecret(P256.privateKey(inboxScalar), theirs, theirs, folderPub)
    }

    /** Seal an arriving stream as a drop: only the folder's public key is needed. */
    fun dropStream(input: InputStream, output: OutputStream, folderPub: ByteArray, name: String, size: Long, added: Long): Long {
        val (prefix, k) = dropStart(folderPub) ?: throw Problem("The folder's way in is damaged.")
        output.write(prefix)
        return sealStream(input, output, k, newFileId(), name, size, added)
    }

    /** With the folder open: a drop becomes a file of the folder, chunk by chunk. */
    fun adoptDrop(input: InputStream, output: OutputStream, inboxScalar: ByteArray, folderPub: ByteArray, folderKey: ByteArray) {
        val dk = dropKey(input.readUpTo(DROP_PREFIX), inboxScalar, folderPub) ?: throw Problem("This file was not sealed for this folder.")
        val (fileId, meta) = readHeader(input.readUpTo(HEADER_SIZE), dk) ?: throw Problem("This file was not sealed for this folder.")
        output.write(header(folderKey, fileId, meta) ?: throw Problem("The file's name could not be sealed."))
        val oldKey = fileKey(dk, fileId)
        val newKey = fileKey(folderKey, fileId)
        var index = 0L
        while (true) {
            val part = input.readUpTo(CHUNK_SIZE + TAG_SIZE)
            val last = part.size < CHUNK_SIZE + TAG_SIZE
            val plain = openChunk(part, oldKey, fileId, index, last) ?: throw Problem("The file is damaged or was cut short.")
            output.write(sealChunk(plain, newKey, fileId, index, last) ?: throw Problem("A part of the file could not be sealed."))
            if (last) return
            index += 1
        }
    }
}
