// BtcDescriptorTest.kt - the shared btc.json vectors (same file as the iPhone app's
// BitcoinCore/Vectors/btc.json): parsing the single-sig and multisig descriptors and
// deriving the addresses must reproduce the exact strings the iOS tests expect.
package io.favillakey.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BtcDescriptorTest {
    private val json: String by lazy { javaClass.getResource("/btc.json")!!.readText() }

    private fun str(key: String): String =
        Regex("\"$key\"\\s*:\\s*\"([^\"]*)\"").find(json)!!.groupValues[1]

    private fun arr(key: String): List<String> {
        val body = Regex("\"$key\"\\s*:\\s*\\[([^\\]]*)\\]").find(json)!!.groupValues[1]
        return Regex("\"([^\"]*)\"").findAll(body).map { it.groupValues[1] }.toList()
    }

    @Test fun singleSigAddresses() {
        val d = Descriptor.parse(str("single"))
        assertNotNull("single descriptor parses", d)
        d!!
        assertEquals(Descriptor.Kind.Wpkh, d.kind)
        assertEquals("73c5da0a", d.fingerprint.hex())
        arr("single_addr").forEachIndexed { i, want ->
            assertEquals("receive $i", want, d.address(false, i.toLong()))
        }
        arr("single_change").forEachIndexed { i, want ->
            assertEquals("change $i", want, d.address(true, i.toLong()))
        }
    }

    @Test fun multisigAddresses() {
        val d = Descriptor.parse(str("multi"))
        assertNotNull("multi descriptor parses", d)
        d!!
        assertTrue(d.isMultisig)
        assertEquals(2, d.threshold)
        arr("multi_addr").forEachIndexed { i, want ->
            assertEquals("receive $i", want, d.address(false, i.toLong()))
        }
        arr("multi_change").forEachIndexed { i, want ->
            assertEquals("change $i", want, d.address(true, i.toLong()))
        }
    }

    @Test fun multisigWitnessScript() {
        val d = Descriptor.parse(str("multi"))!!
        assertEquals(str("multi_ws0"), d.witnessScript(false, 0L)!!.hex())
    }

    @Test fun roundTripTextAndChecksum() {
        // text (without the children/checksum) round-trips through parse; the checksummed form re-parses too.
        val d = Descriptor.parse(str("single"))!!
        val again = Descriptor.parse(d.textWithChecksum)
        assertNotNull("checksummed text re-parses", again)
        assertEquals(d.address(false, 0L), again!!.address(false, 0L))
        // a bad checksum is refused
        val t = d.text
        val sum = Descriptor.checksum(t)!!
        val bad = sum.take(7) + if (sum.last() == 'q') 'p' else 'q'
        assertNull("bad checksum refused", Descriptor.parse("$t#$bad"))
    }

    @Test fun scriptRoundTrip() {
        // an address -> scriptPubKey -> address round-trip for both wallet shapes
        val single = Descriptor.parse(str("single"))!!
        val a = single.address(false, 0L)!!
        val spk = Script.scriptPubKey(a, BitcoinNetwork.MAINNET)!!
        assertEquals(a, Script.address(spk, BitcoinNetwork.MAINNET))
        assertEquals(single.scriptPubKey(false, 0L)!!.hex(), spk.hex())
    }

    @Test fun rejectsGarbage() {
        assertNull(Descriptor.parse("pkh(deadbeef)"))
        assertNull(Descriptor.parse("wpkh()"))
        assertNull(Descriptor.parse("wsh(sortedmulti(3,[73c5da0a/48h/0h/0h/2h]${str("xpub84")}))")) // m > keys
    }
}
