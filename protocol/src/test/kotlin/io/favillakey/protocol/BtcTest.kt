package io.favillakey.protocol
import org.junit.Assert.*
import org.junit.Test
class BtcTest {
    private fun hx(s: String) = ByteArray(s.length/2){ ((Character.digit(s[it*2],16) shl 4) or Character.digit(s[it*2+1],16)).toByte() }
    @Test fun ripemd160Vectors() {
        assertEquals("9c1185a5c5e9fc54612808977ee8f548b2258d31", BtcHash.ripemd160(ByteArray(0)).hex())
        assertEquals("8eb208f7e05d987a9b044a8e98c6b087f15a0bfc", BtcHash.ripemd160("abc".toByteArray()).hex())
    }
    @Test fun hash160() {
        // HASH160 of the 33-byte compressed pubkey from the BIP143 example
        val pk = hx("0279be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798")
        assertEquals("751e76e8199196d454941c45d1b3a323f1433bd6", BtcHash.hash160(pk).hex())
    }
    @Test fun base58Check() {
        // version 0x00 + HASH160 -> mainnet P2PKH "1..."
        val addr = Base58.checkEncode(hx("00751e76e8199196d454941c45d1b3a323f1433bd6"))
        assertEquals("1BgGZ9tcN4rm9KBzDn7KprQz87SZ26SAMH", addr)
        assertArrayEquals(hx("00751e76e8199196d454941c45d1b3a323f1433bd6"), Base58.checkDecode(addr))
        assertNull(Base58.checkDecode("1BgGZ9tcN4rm9KBzDn7KprQz87SZ26SAMx")) // bad checksum
    }
    @Test fun bech32V0() {
        // BIP-173 vector
        assertEquals("bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t4",
            Bech32.address("bc", 0, hx("751e76e8199196d454941c45d1b3a323f1433bd6")))
        val d = Bech32.decodeAddress("bc", "bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t4")!!
        assertEquals(0, d.first); assertEquals("751e76e8199196d454941c45d1b3a323f1433bd6", d.second.hex())
    }
    @Test fun bech32mV1() {
        // BIP-350 taproot vector
        val prog = hx("79be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798")
        val a = Bech32.address("bc", 1, prog)!!
        assertEquals("bc1p0xlxvlhemja6c4dqv22uapctqupfhlxm9h8z3k2e72q4k9hcz7vqzk5jj0", a)
        val d = Bech32.decodeAddress("bc", a)!!
        assertEquals(1, d.first); assertArrayEquals(prog, d.second)
    }
    @Test fun bech32RejectsWrongHrp() {
        assertNull(Bech32.decodeAddress("tb", "bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t4"))
    }
}
