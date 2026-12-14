package io.favillakey.protocol
import org.junit.Assert.*
import org.junit.Test
class BtcECTest {
    private fun hx(s: String) = ByteArray(s.length/2){ ((Character.digit(s[it*2],16) shl 4) or Character.digit(s[it*2+1],16)).toByte() }
    @Test fun pointParseRoundTrip() {
        // G compressed -> point -> compressed
        val g = hx("0279be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798")
        val pt = Secp256k1.point(g)!!
        assertArrayEquals(g, Secp256k1.compressed(pt))
        assertTrue(Secp256k1.isValidPublicKey(g))
        assertFalse(Secp256k1.isValidPublicKey(hx("02".padEnd(66,'0'))))  // x=0 not on curve
    }
    @Test fun bip32PublicDerivation() {
        // BIP-32 test vector 1: xpub of m/0H, derive non-hardened child 1 -> xpub of m/0H/1
        val m0h = HDKey.fromBase58("xpub68Gmy5EdvgibQVfPdqkBBCHxA5htiqg55crXYuXoQRKfDBFA1WEjWgP6LHhwBZeNK1VTsfTFUHCdrfp1bgwQ9xv5ski8PX9rL2dZXvgGDnw")!!
        val child = m0h.child(1)!!
        assertEquals("xpub6ASuArnXKPbfEwhqN6e3mwBcDTgzisQN1wXN9BJcM47sSikHjJf3UFHKkNAWbWMiGj7Wf5uMash7SyYq527Hqck2AxYysAA7xmALppuCkwQ", child.base58)
    }
    @Test fun hardenedChildRefused() {
        val m0h = HDKey.fromBase58("xpub68Gmy5EdvgibQVfPdqkBBCHxA5htiqg55crXYuXoQRKfDBFA1WEjWgP6LHhwBZeNK1VTsfTFUHCdrfp1bgwQ9xv5ski8PX9rL2dZXvgGDnw")!!
        assertNull(m0h.child(BIP32Path.HARDENED))
    }
    @Test fun derivePathToAddress() {
        // From an account xpub, m/0/0 should give a spendable pubkey; check hash160 length and a bech32 address forms.
        val acct = HDKey.fromBase58("xpub68Gmy5EdvgibQVfPdqkBBCHxA5htiqg55crXYuXoQRKfDBFA1WEjWgP6LHhwBZeNK1VTsfTFUHCdrfp1bgwQ9xv5ski8PX9rL2dZXvgGDnw")!!
        val leaf = acct.derive(listOf(0L, 0L))!!
        val h160 = BtcHash.hash160(leaf.publicKey)
        assertEquals(20, h160.size)
        assertTrue(Bech32.address("bc", 0, h160)!!.startsWith("bc1q"))
    }
    @Test fun parseDER() {
        // A DER sig: 30 44 02 20 <r32> 02 20 <s32>
        val der = hx("3044022011111111111111111111111111111111111111111111111111111111111111110220222222222222222222222222222222222222222222222222222222222222222")
        // (make it well-formed: lengths must match; build properly)
        val r = ByteArray(32){0x11}; val s = ByteArray(32){0x22}
        val good = hx("3044") + hx("0220") + r + hx("0220") + s
        val p = Secp256k1.parseDER(good)!!
        assertArrayEquals(r, p.first); assertArrayEquals(s, p.second)
    }
    @Test fun bip32PathParse() {
        assertEquals(listOf(84L or BIP32Path.HARDENED, 0L or BIP32Path.HARDENED, 0L or BIP32Path.HARDENED), BIP32Path.parse("m/84'/0'/0'"))
        assertEquals("84h/0h/0h", BIP32Path.text(BIP32Path.parse("84h/0h/0h")!!))
    }
}
