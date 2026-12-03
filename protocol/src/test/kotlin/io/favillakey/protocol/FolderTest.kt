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
