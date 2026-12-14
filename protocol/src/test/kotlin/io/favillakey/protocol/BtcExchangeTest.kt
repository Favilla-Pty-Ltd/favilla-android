// BtcExchangeTest.kt - reading a signer's export (crypto-account UR, text
// descriptor, Coldcard JSON) into keys, and a multisig wallet config out and
// back. Mirrors the exchange checks in favilla-ios btctests main.swift.
package io.favillakey.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BtcExchangeTest {
    private val json: String by lazy { javaClass.getResource("/btc.json")!!.readText() }
    private fun str(key: String) = Regex("\"$key\"\\s*:\\s*\"([^\"]*)\"").find(json)!!.groupValues[1]

    private val single = Descriptor.parse(str("single"))!!
    private val multi = Descriptor.parse(str("multi"))!!

    private fun fpInt(fp: ByteArray): ULong = fp.fold(0uL) { acc, b -> (acc shl 8) or (b.toULong() and 0xFFuL) }

    private fun hd(k: DescriptorKey, tag: ULong): URCBOR {
        val comps = ArrayList<URCBOR>()
        for (p in k.path) { comps.add(URCBOR.Uint((p and 0x7FFFFFFFL).toULong())); comps.add(URCBOR.Bool_(p >= BIP32Path.HARDENED)) }
        return URCBOR.Tagged(tag, URCBOR.Tagged(303uL, URCBOR.Map_(listOf(
            URCBOR.Uint(3uL) to URCBOR.Bytes(k.key.publicKey),
            URCBOR.Uint(4uL) to URCBOR.Bytes(k.key.chainCode),
            URCBOR.Uint(6uL) to URCBOR.Tagged(304uL, URCBOR.Map_(listOf(
                URCBOR.Uint(1uL) to URCBOR.Arr(comps),
                URCBOR.Uint(2uL) to URCBOR.Uint(fpInt(k.fingerprint)),
                URCBOR.Uint(3uL) to URCBOR.Uint(k.path.size.toULong()),
            ))),
            URCBOR.Uint(8uL) to URCBOR.Uint(fpInt(k.key.parentFingerprint)),
        ))))
    }

    @Test fun cryptoAccount() {
        val k0 = single.keys[0]
        val c0 = multi.keys.first { it.fingerprint.contentEquals(k0.fingerprint) }
        val acct = URCBOR.Map_(listOf(
            URCBOR.Uint(1uL) to URCBOR.Uint(fpInt(k0.fingerprint)),
            URCBOR.Uint(2uL) to URCBOR.Arr(listOf(hd(k0, 404uL), hd(c0, 401uL))),
        )).encoded()
        val offered = Exchange.keys("crypto-account", acct)
        assertEquals(2, offered.size)
        assertEquals(k0, offered[0].key); assertTrue(!offered[0].multisig)
        assertEquals(c0, offered[1].key); assertTrue(offered[1].multisig)
        assertEquals(str("xpub84"), offered[0].key.key.base58)
    }

    @Test fun textDescriptorAndColdcardJson() {
        val k0 = single.keys[0]
        val c0 = multi.keys.first { it.fingerprint.contentEquals(k0.fingerprint) }
        assertEquals(k0, Exchange.keys(str("single")).first().key)
        val cc = "{\"xfp\":\"${str("fp").uppercase()}\",\"p2wsh_deriv\":\"m/48'/0'/0'/2'\",\"p2wsh\":\"${str("Zpub48")}\"}"
        val got = Exchange.keys(cc).first()
        assertTrue(got.multisig && got.key.path == c0.path && got.key.key.publicKey.contentEquals(c0.key.publicKey))
    }

    @Test fun multisigConfigRoundTrip() {
        val cfg = Exchange.multisigConfig("Family vault", multi)!!
        assertTrue(cfg.contains("Policy: 2 of 3"))
        assertTrue(cfg.contains("Format: P2WSH"))
        assertTrue(cfg.contains("Derivation: m/48'/0'/0'/2'"))
        assertTrue(cfg.contains("${str("fp").uppercase()}: xpub"))
        val back = Exchange.descriptorFromMultisigConfig(cfg)!!
        assertEquals("Family vault", back.first)
        assertEquals(multi.textWithChecksum, back.second.textWithChecksum)
    }

    @Test fun psbtQrRoundTrip() {
        val fund = Regex("\"fund\"\\s*:\\s*\\[([^\\]]*)\\]").find(json)!!.groupValues[1]
        val fund0 = Regex("\"([^\"]*)\"").find(fund)!!.groupValues[1].unhex()
        val fundId = Regex("\"fund_txid\"\\s*:\\s*\\[([^\\]]*)\\]").find(json)!!.groupValues[1]
        val id0 = Regex("\"([^\"]*)\"").find(fundId)!!.groupValues[1]
        val coin = Coin(id0, 1, 150_000, false, 0, 800_000, fund0)
        val sp = Spend.make(single, listOf(coin), listOf(Spend.Payment("bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t4", 100_000)), 5.0, 1)
        val enc = Exchange.psbtEncoder(sp.psbt)
        val dec = URDecoder()
        var n = 0
        while (!dec.isComplete && n < 200) { dec.receive(enc.nextPart()); n += 1 }
        assertTrue(dec.isComplete && enc.seqLen <= 32)
        val back = Exchange.psbt(dec.type ?: "", dec.result!!)!!
        assertEquals(sp.psbt.serialized().hex(), back.serialized().hex())
    }
}
