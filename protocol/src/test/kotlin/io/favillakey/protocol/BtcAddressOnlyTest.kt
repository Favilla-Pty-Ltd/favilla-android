package io.favillakey.protocol
import org.junit.Assert.*
import org.junit.Test
class BtcAddressOnlyTest {
    private fun prog(seed: Int) = ByteArray(20){ (seed + it).toByte() }
    @Test fun fvabRoundTrip() {
        val s = AddressSet(byteArrayOf(0x73.toByte(),0xc5.toByte(),0xda.toByte(),0x0a.toByte()))
        for (i in 0L until 100L) s.receive[i] = prog(i.toInt())
        for (i in 0L until 20L) s.change[i] = prog(1000 + i.toInt())
        val raw = s.serialized()
        val back = AddressSet.fvab(raw)
        assertArrayEquals(s.fingerprint, back.fingerprint)
        assertEquals(100, back.receive.size); assertEquals(20, back.change.size)
        assertArrayEquals(prog(5), back.receive[5L])
        assertArrayEquals(raw, back.serialized())
    }
    @Test fun nextBatchAndUnused() {
        val s = AddressSet(ByteArray(4))
        for (i in 0L until 100L) s.receive[i] = prog(i.toInt())
        for (i in 0L until 20L) s.change[i] = prog(i.toInt())
        assertEquals(1L, s.nextBatch)            // batch 0 held whole
        assertEquals(100, s.unused(false, 0L))
        assertEquals(0, s.unused(false, 100L))
    }
    @Test fun mergeConflictRefused() {
        val a = AddressSet(ByteArray(4)); a.receive[0L] = prog(1)
        val b = AddressSet(ByteArray(4)); b.receive[0L] = prog(2)  // same index, different program
        try { a.merge(b); fail("should conflict") } catch (e: AddressSet.Problem.Conflict) { assertFalse(e.change); assertEquals(0L, e.index) }
    }
    @Test fun otherKeyRefused() {
        val a = AddressSet(byteArrayOf(1,2,3,4)); val b = AddressSet(byteArrayOf(9,9,9,9))
        try { a.merge(b); fail() } catch (e: AddressSet.Problem.OtherKey) {}
    }
    @Test fun badBatchRefused() {
        try { AddressSet.fvab("XXXX".toByteArray()); fail() } catch (e: AddressSet.Problem.NotABatch) {}
    }
    @Test fun psbtHint() {
        val p = PSBT.create(BitcoinTx().also { it.inputs.add(TxIn(ByteArray(32), 0)); it.outputs.add(TxOut(1000, ByteArray(22))) })
        val v = FavillaHint.value(byteArrayOf(0x73.toByte(),0xc5.toByte(),0xda.toByte(),0x0a.toByte()), change = false, index = 7)
        p.inputs[0].hint = v
        assertArrayEquals(v, p.inputs[0].hint)
        assertEquals(1, p.inputs[0].unknown.size)
    }
}
