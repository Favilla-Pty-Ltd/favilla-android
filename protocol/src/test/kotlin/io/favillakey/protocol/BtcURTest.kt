package io.favillakey.protocol
import org.junit.Assert.*
import org.junit.Test
class BtcURTest {
    private fun hx(s: String) = ByteArray(s.length/2){ ((Character.digit(s[it*2],16) shl 4) or Character.digit(s[it*2+1],16)).toByte() }
    @Test fun crc32Known() {
        assertEquals(0xCBF43926u, Crc32.checksum("123456789".toByteArray()))
    }
    @Test fun bytewordsRoundTrip() {
        val d = hx("00112233445566778899aabbccddeeff")
        assertArrayEquals(d, Bytewords.decode(Bytewords.encode(d)))
        assertNull(Bytewords.decode("zzzz"))  // not bytewords
    }
    @Test fun cborRoundTrip() {
        val v = URCBOR.Map_(listOf(
            URCBOR.Uint(1uL) to URCBOR.Bytes(hx("deadbeef")),
            URCBOR.Uint(2uL) to URCBOR.Arr(listOf(URCBOR.Uint(10uL), URCBOR.Text("hi"))),
        ))
        val enc = v.encoded()
        val dec = URCBOR.decode(enc)!!
        assertArrayEquals(hx("deadbeef"), dec[1uL]!!.data)
        assertEquals(10uL, dec[2uL]!!.list!![0].uintValue)
        assertArrayEquals(enc, dec.encoded())
    }
    @Test fun singlePartUr() {
        val cbor = URCBOR.Bytes(hx("0102030405")).encoded()
        val enc = UREncoder("bytes", cbor)
        assertTrue(enc.isSinglePart)
        val part = enc.nextPart()
        assertTrue(part.startsWith("ur:bytes/"))
        val dec = URDecoder(); assertTrue(dec.receive(part)); assertTrue(dec.isComplete)
        assertArrayEquals(cbor, dec.result)
    }
    @Test fun multiPartFountainRoundTrip() {
        val cbor = URCBOR.Bytes(ByteArray(900){ (it and 0xFF).toByte() }).encoded()
        val enc = UREncoder("crypto-psbt", cbor, maxFragment = 100)
        assertFalse(enc.isSinglePart)
        val dec = URDecoder()
        var guard = 0
        while (!dec.isComplete && guard++ < 1000) dec.receive(enc.nextPart())
        assertTrue(dec.isComplete)
        assertArrayEquals(cbor, dec.result)
        assertEquals("crypto-psbt", dec.type)
    }
    @Test fun multiPartWithGaps() {
        // Drop every 3rd part; the fountain should still recover.
        val cbor = URCBOR.Bytes(ByteArray(600){ it.toByte() }).encoded()
        val enc = UREncoder("bytes", cbor, maxFragment = 80)
        val dec = URDecoder()
        var i = 0; var guard = 0
        while (!dec.isComplete && guard++ < 5000) { val p = enc.nextPart(); i++; if (i % 3 != 0) dec.receive(p) }
        assertTrue(dec.isComplete); assertArrayEquals(cbor, dec.result)
    }
}
