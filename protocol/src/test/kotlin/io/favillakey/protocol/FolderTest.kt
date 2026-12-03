// The sealed folder's vectors, the same as the iPhone app's (favilla-ios
// Tests/main.swift), made with an independent implementation (HKDF and AES-GCM
// from Python's cryptography). Firmware issue #111, 3 Dec 2026.
package io.favillakey.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

class FolderTest {
    private val key = ByteArray(32) { it.toByte() }
    private val challenge = ByteArray(32) { (0xa0 + it).toByte() }
    private val answer = "6d5b3ca4fbfae5c23e9ae2ccfa3f7a5d9624fa84427699c27f80274bfa080b9e".unhex()
    private val fileId = ByteArray(16) { (0x10 + it).toByte() }
    private val metaNonce = ByteArray(12) { (0x30 + it).toByte() }
    private val added = 1_796_256_000L
    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).hex()

    @Test fun keyBytes() {
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }
        assertArrayEquals(answer, mac.doFinal("FAVILLA-FOLDER-ANSWER-v1\u0000".toByteArray() + challenge))
        assertArrayEquals(bytesOf(1) + challenge, SealedFolder.openBody(listOf(challenge)))
        assertArrayEquals(bytesOf(2) + challenge + answer, SealedFolder.openBody(listOf(challenge, answer)))
        assertNull(SealedFolder.openBody(emptyList())); assertNull(SealedFolder.openBody(listOf(challenge, challenge, challenge)))
        assertNull(SealedFolder.openBody(listOf(challenge.copyOf(31))))
        assertTrue(SealedFolder.parseResult(bytesOf(0)) is SealedFolder.Outcome.Asking)
        assertTrue(SealedFolder.parseResult(bytesOf(2)) is SealedFolder.Outcome.Refused)
        assertTrue(SealedFolder.parseResult(bytesOf(3)) is SealedFolder.Outcome.TimedOut)
        assertTrue(SealedFolder.parseResult(bytesOf(4)) is SealedFolder.Outcome.Nothing)
        val one = SealedFolder.parseResult(bytesOf(1, 1) + answer) as SealedFolder.Outcome.Done
        assertEquals(1, one.answers.size); assertArrayEquals(answer, one.answers[0])
        val two = SealedFolder.parseResult(bytesOf(1, 2) + answer + challenge) as SealedFolder.Outcome.Done
        assertArrayEquals(challenge, two.answers[1])
        assertNull(SealedFolder.parseResult(ByteArray(0))); assertNull(SealedFolder.parseResult(bytesOf(1, 2) + answer))
        assertNull(SealedFolder.parseResult(bytesOf(1, 1) + answer + bytesOf(0))); assertNull(SealedFolder.parseResult(bytesOf(1, 3) + answer + answer + answer))
        assertNull(SealedFolder.parseResult(bytesOf(0, 0))); assertNull(SealedFolder.parseResult(bytesOf(9)))
    }

    @Test fun theKeysVectors() {
        val a1 = "063986177fd00c81e5877c15d1e29f8bc8b777dc3f0d8876fc10862b007a6d91".unhex(); val a2 = "d1729ecc1e1bc55dc31130f79abe7eba71cb641ee4aba22091e687135baf5aef".unhex()
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }
        assertArrayEquals(a1, mac.doFinal("FAVILLA-FOLDER-ANSWER-v1\u0000".toByteArray() + ByteArray(32) { (0x20 + it).toByte() }))
        val a = AppChannel.open("c7a0a1a2a3a4a5a6a707000000e4a81a6a5580e63f16add24498bb9a2d106f73383f535f5184f986d8e4070d9f53a00108920ddbb0e63277737237623bd6e12af5fd3a5102ba2ed4130d422ecd9b3446b5c91f1d20283aa3d5ba8e4857dce8".unhex(), Credentials(key, "a0a1a2a3a4a5a6a7".unhex()))
        assertEquals(0xC7, a.rsp); assertEquals(7L, a.ctr)
        val done = SealedFolder.parseResult(a.body) as SealedFolder.Outcome.Done
        assertArrayEquals(a1, done.answers[0]); assertArrayEquals(a2, done.answers[1])
    }

    @Test fun wayInWhileLocked() {
        val scalar = ByteArray(32) { 0x44 }
        val pub = "045b36890dacbd7c9a96bb74a1ee28b3d2d75b72e09a20ef25cf8e6fd8a9f0350d0e14bed8d4682a34d83538bdff5b96e89a6666ec0db5745d02fa1210072df75a".unhex()
        val inbox = SealedFolder.makeInbox(key, scalar, pub, ByteArray(12) { (0x60 + it).toByte() })!!
        assertEquals("606162636465666768696a6b49eda687c87311428d86f52abf752aaa3d4518cb0e065938f7b985cfa06090eb255ab978f48157b8651538f565e81635", inbox.sealedKey.hex())
        assertArrayEquals(scalar, SealedFolder.inboxScalar(inbox, key))
        assertNull(SealedFolder.inboxScalar(inbox, ByteArray(32) { (it + 1).toByte() }))
        val file = P256.privateKey(ByteArray(32) { 0x33 }) to "0451a7580833898ea1b183cbd7350a4099078c6ef1c1e18e970cd7683035f25e7d0110522712b0b5a7cff081685486984a94e6831edac46e7360fa9d834a7a81a1".unhex()
        val (prefix, k) = SealedFolder.dropStart(pub, file)!!
        assertEquals("46564431" + "0451a7580833898ea1b183cbd7350a4099078c6ef1c1e18e970cd7683035f25e7d0110522712b0b5a7cff081685486984a94e6831edac46e7360fa9d834a7a81a1", prefix.hex())
        assertEquals("2b471a9ff212f5cb9db32ed1d982bcd2ba9d5419cc32e6fb6dc6d112baa1910b", k.hex())
        assertArrayEquals(k, SealedFolder.dropKey(prefix, scalar, pub))
        assertNull(SealedFolder.dropKey(prefix.copyOf().also { it[3] = '2'.code.toByte() }, scalar, pub))
        val three = ByteArray(150_000) { ((it * 7) % 256).toByte() }
        val drop = java.io.ByteArrayOutputStream()
        assertEquals(150_000L, SealedFolder.dropStream(java.io.ByteArrayInputStream(three), drop, pub, "Mail attachment.pdf", 150_000, added))
        assertNull(SealedFolder.openData(drop.toByteArray().copyOfRange(69, drop.size()), key))
        val adopted = java.io.ByteArrayOutputStream()
        SealedFolder.adoptDrop(java.io.ByteArrayInputStream(drop.toByteArray()), adopted, scalar, pub, key)
        val (meta, back) = SealedFolder.openData(adopted.toByteArray(), key)!!
        assertEquals(SealedFolder.Meta("Mail attachment.pdf", 150_000, added), meta); assertArrayEquals(three, back)
        try { SealedFolder.adoptDrop(java.io.ByteArrayInputStream(drop.toByteArray()), java.io.ByteArrayOutputStream(), ByteArray(32) { 0x33 }, pub, key); org.junit.Assert.fail() } catch (e: SealedFolder.Problem) { }
    }

    @Test fun byQr() {
        val challenge2 = ByteArray(32) { (0x40 + it).toByte() }
        val answer2 = "d1729ecc1e1bc55dc31130f79abe7eba71cb641ee4aba22091e687135baf5aef".unhex()
        val app = P256.privateKey(ByteArray(32) { 0x11 }) to "040217e617f0b6443928278f96999e69a23a4f2c152bdf6d6cdf66e5b80282d4ed194a7debcb97712d2dda3ca85aa8765a56f45fc758599652f2897c65306e5794".unhex()
        val keySide = P256.privateKey(ByteArray(32) { 0x22 }) to "04d65a93977caa3d1b081852ff57a79e465f1660577304baead505dd3a48589cf350185e895372df6221ea3a137557e473fddb6755f05bd507c3c533fce9c91285".unhex()
        val askText = "FVFOLDER1:02A0A1A2A3A4A5A6A7A8A9AAABACADAEAFB0B1B2B3B4B5B6B7B8B9BABBBCBDBEBF404142434445464748494A4B4C4D4E4F505152535455565758595A5B5C5D5E5F040217E617F0B6443928278F96999E69A23A4F2C152BDF6D6CDF66E5B80282D4ED194A7DEBCB97712D2DDA3CA85AA8765A56F45FC758599652F2897C65306E5794"
        val answerText = "FVFOLDERA1:04D65A93977CAA3D1B081852FF57A79E465F1660577304BAEAD505DD3A48589CF350185E895372DF6221EA3A137557E473FDDB6755F05BD507C3C533FCE9C91285505152535455565758595A5B3BD35271D7F231CC605DED80F83C0A00FF90EBC094906EAB8E3D0F7F3D546E7314BD9839A8BD93E1DA0B0243642E39BE954B4F04E8832CF173C179E2489145B4B2D639B213E735B19B5599DFDCA5945E"
        val ask = SealedFolder.qrAsk(listOf(challenge, challenge2), app)!!
        assertEquals(askText, ask.text)
        val got = SealedFolder.qrOpen(answerText, ask)!!
        assertArrayEquals(answer, got[0]); assertArrayEquals(answer2, got[1])
        assertNotNull(SealedFolder.qrOpen("  " + answerText.lowercase() + "\n", ask))
        val mac = { c: ByteArray -> Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal("FAVILLA-FOLDER-ANSWER-v1\u0000".toByteArray() + c) }
        assertEquals(answerText, SealedFolder.qrAnswer(askText, keySide, ByteArray(12) { (0x50 + it).toByte() }, mac))
        assertNull(SealedFolder.qrOpen(answerText, SealedFolder.qrAsk(listOf(challenge, challenge2))!!))
        assertNull(SealedFolder.qrOpen(answerText, SealedFolder.qrAsk(listOf(challenge2, challenge), app)!!))
        val bent = answerText.toCharArray().also { it[200] = if (it[200] == '0') '1' else '0' }
        assertNull(SealedFolder.qrOpen(String(bent), ask)); assertNull(SealedFolder.qrOpen(askText, ask)); assertNull(SealedFolder.qrOpen(answerText.dropLast(2), ask))
        assertNull(SealedFolder.qrAnswer(answerText) { it }); assertNull(SealedFolder.qrAsk(emptyList()))
    }

    @Test fun wrap() {
        val w = SealedFolder.seal(key, challenge, answer, ByteArray(12) { it.toByte() })!!
        assertEquals("000102030405060708090a0b7588dd0bcedf6074b51344856f13974b376a7d5957aab9be6591f8741ad1ecdd3206dc01403d85101adbdebb480c39d8", w.wrap.hex())
        assertArrayEquals(key, SealedFolder.open(w, answer))
        assertNull(SealedFolder.open(w, answer.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }))
        assertNull(SealedFolder.open(SealedFolder.Wrap(challenge.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }, w.wrap), answer))
        val fresh = SealedFolder.seal(key, answer, challenge)!!
        assertArrayEquals(key, SealedFolder.open(fresh, challenge))
    }

    @Test fun oneFile() {
        val plain = "sealed folder test".toByteArray()
        val sealed = SealedFolder.sealData(plain, key, fileId, "Deed.pdf", added, metaNonce)!!
        assertEquals(1024 + 18 + 16, sealed.size)
        assertEquals("46564631101112131415161718191a1b1c1d1e1f0033303132333435363738393a3bff897bc0f8ff225af3a32992bb1da9dde089c04ddf60d78d6fb0802fa0530a0f3b76e915ca4cf1", sealed.copyOf(73).hex())
        assertEquals("f43b2f7cddad81d09649ab112d4bb8766a959bce958a15ffd39945859cd4cfa5f531", sealed.copyOfRange(1024, sealed.size).hex())
        assertEquals("a576abf5b2c27503e05886bd3276405ed0190f92e288f9f4085df19ea7ef91da", sha(sealed))
        val (meta, back) = SealedFolder.openData(sealed, key)!!
        assertArrayEquals(plain, back); assertEquals(SealedFolder.Meta("Deed.pdf", 18, added), meta)
        assertNull(SealedFolder.openData(sealed, ByteArray(32) { (it + 1).toByte() }))
        assertNull(SealedFolder.openData(sealed.copyOf(sealed.size - 1), key)); assertNull(SealedFolder.openData(sealed.copyOf(1024), key))
        assertNull(SealedFolder.openData(sealed.copyOf().also { it[1030] = (it[1030].toInt() xor 1).toByte() }, key))
        assertNull(SealedFolder.openData(sealed.copyOf().also { it[5] = (it[5].toInt() xor 1).toByte() }, key))
    }

    @Test fun chunks() {
        val big = ByteArray(65536) { (it % 251).toByte() }
        val sealed = SealedFolder.sealData(big, key, fileId, "Deed.pdf", added, metaNonce)!!
        assertEquals(66592, sealed.size)
        assertEquals("25cd26591e3210393163f5b392487d09f3ad7507b2ee6de5ad1ec350fca2a098", sha(sealed))
        assertArrayEquals(big, SealedFolder.openData(sealed, key)!!.second)
        assertNull(SealedFolder.openData(sealed.copyOf(sealed.size - 16), key))
        val three = ByteArray(150_000) { ((it * 7) % 256).toByte() }
        assertArrayEquals(three, SealedFolder.openData(SealedFolder.sealData(three, key, fileId, "a", 1)!!, key)!!.second)
        assertEquals(SealedFolder.Meta("File", 0, 1), SealedFolder.openData(SealedFolder.sealData(ByteArray(0), key, fileId, "", 1)!!, key)!!.first)
        assertEquals(254, SealedFolder.fitName("é".repeat(200)).toByteArray().size)
        assertEquals("a-b.pdf", SealedFolder.fitName(" a/b.pdf\n"))
        assertNotNull(SealedFolder.header(key, fileId, SealedFolder.Meta("x".repeat(400), 1, 1)))
    }
}
