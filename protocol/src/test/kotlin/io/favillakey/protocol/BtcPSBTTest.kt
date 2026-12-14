package io.favillakey.protocol
import org.junit.Assert.*
import org.junit.Test
class BtcPSBTTest {
    private fun hx(s: String) = ByteArray(s.length/2){ ((Character.digit(s[it*2],16) shl 4) or Character.digit(s[it*2+1],16)).toByte() }
    private fun vec(): Map<String,String> {
        val t = BtcPSBTTest::class.java.getResourceAsStream("/psbt_vector.json")!!.readBytes().toString(Charsets.UTF_8)
        // tiny JSON string-field reader (values are plain strings, no escapes)
        val m = HashMap<String,String>()
        Regex("\"(\\w+)\"\\s*:\\s*\"([^\"]*)\"").findAll(t).forEach { m[it.groupValues[1]] = it.groupValues[2] }
        return m
    }
    @Test fun parseUnsigned() {
        val v = vec()
        val p = PSBT.fromBase64(v["unsigned"]!!)!!
        assertEquals(1, p.inputs.size); assertEquals(2, p.outputs.size)
        assertEquals(100000L, p.spent(0)!!.value)
        assertFalse(p.isFullySigned)
    }
    @Test fun mergeVerifiesAndFinalizes() {
        val v = vec()
        val p = PSBT.fromBase64(v["unsigned"]!!)!!
        val signed = PSBT.fromBase64(v["signed"]!!)!!
        val n = p.merge(signed)                 // runs verifies() against the real embit signature
        assertEquals(1, n)
        assertTrue(p.isFullySigned)
        val fin = p.finalized()!!
        assertEquals(v["txid"], fin.txid)
        assertEquals(v["final_tx"], fin.serialized(true).hex())
    }
    @Test fun mergeRejectsBadSignature() {
        val v = vec()
        val p = PSBT.fromBase64(v["unsigned"]!!)!!
        val signed = PSBT.fromBase64(v["signed"]!!)!!
        // Corrupt the signature's s value; merge must refuse the whole thing.
        val s0 = signed.inputs[0].partialSigs[0]
        val bad = s0.second.copyOf(); bad[bad.size - 3] = (bad[bad.size - 3].toInt() xor 0xFF).toByte()
        signed.inputs[0].partialSigs[0] = s0.first to bad
        try { p.merge(signed); fail("should reject bad signature") }
        catch (e: PSBT.MergeProblem.BadSignature) { assertEquals(0, e.input) }
    }
    @Test fun roundTripSerialize() {
        val v = vec()
        val raw = java.util.Base64.getDecoder().decode(v["unsigned"]!!)
        assertArrayEquals(raw, PSBT.parse(raw)!!.serialized())
    }
}
