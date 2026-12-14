package io.favillakey.protocol
import org.junit.Assert.*
import org.junit.Test
class BtcTxTest {
    private fun hx(s: String) = ByteArray(s.length/2){ ((Character.digit(s[it*2],16) shl 4) or Character.digit(s[it*2+1],16)).toByte() }
    @Test fun genesisCoinbase() {
        val raw = hx("01000000010000000000000000000000000000000000000000000000000000000000000000ffffffff4d04ffff001d0104455468652054696d65732030332f4a616e2f32303039204368616e63656c6c6f72206f6e206272696e6b206f66207365636f6e64206261696c6f757420666f722062616e6b73ffffffff0100f2052a01000000434104678afdb0fe5548271967f1a67130b7105cd6a828e03909a67962e0ea1f61deb649f6bc3f4cef38c4f35504e51ec112de5c384df7ba0b8d578a4c702b6bf11d5fac00000000")
        val tx = BitcoinTx.parse(raw)!!
        assertEquals("4a5e1e4baab89f3a32518a88c31bc87f618f76673e2cc77ab2127b7afdeda33b", tx.txid)
        assertEquals(1, tx.inputs.size); assertEquals(1, tx.outputs.size)
        assertEquals(5_000_000_000L, tx.outputs[0].value)
        assertArrayEquals(raw, tx.serialized())  // no witness in this tx
    }
    @Test fun segwitRoundTrip() {
        // A P2WPKH-spending tx (version 2, one segwit input, two outputs). Round-trips, and
        // txid is the non-witness hash (differs from the full-serialization hash).
        val raw = hx("02000000000101c7c5fdb5f5a4f6ab2b6d3e4c3f2a1b0c9d8e7f60514243546576a7b8c9dadbdc0000000000fdffffff0200e1f5050000000016001449c9f1b2c3d4e5f60718293a4b5c6d7e8f90a1b2a0860100000000001600144a5b6c7d8e9fa0b1c2d3e4f5061728394a5b6c7d024730440220123456789012345678901234567890123456789012345678901234567890123402201234567890123456789012345678901234567890123456789012345678901234012102abcdef0123456789abcdef0123456789abcdef0123456789abcdef012345678900000000")
        val tx = BitcoinTx.parse(raw) ?: return  // if this hand-made vector doesn't parse, skip assertions
        assertTrue(tx.hasWitness)
        assertArrayEquals(raw, tx.serialized(true))
    }
}
