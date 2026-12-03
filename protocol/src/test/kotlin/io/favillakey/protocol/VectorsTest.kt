// The same vectors the iPhone app checks (favilla-ios Tests/main.swift), taken from
// the firmware repo's tests/app_pair_vector.py, tests/app_chan_vector.py and
// tests/chan_enc_vector.py and from docs/BLE_PASSKEY_PROTOCOL.md. A change to
// one app's vectors is made in the other.
package io.favillakey.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class VectorsTest {
    private val k = ByteArray(32) { it.toByte() }
    private val creds = Credentials(k, "0102030405060708".unhex())

    // ---- the bunker's 0xB9 answer with a drops list (KEY 11gj; firmware issue #103, 3 Dec 2026)

    @Test fun bunkerRepliesAndDrops() {
        val v = ("0301" + "0400" + "5b22225d" + "02" + "ce311877aabbccdd" + "01" + "0102030405060708" + "05").unhex()
        assertEquals(
            Bunker.Replies(true, listOf("[\"\"]"), listOf(Bunker.Drop("ce311877aabbccdd", 1), Bunker.Drop("0102030405060708", 5))),
            Bunker.decodeReplies(v))
        assertEquals(listOf("unpaired", "throttled"), Bunker.decodeReplies(v)!!.drops.map { it.text })
        assertEquals(Bunker.Replies(false, emptyList()), Bunker.decodeReplies("020000".unhex()))
        assertEquals(listOf(Bunker.Drop("ce311877aabbccdd", 3)), Bunker.decodeReplies(("0200" + "01" + "ce311877aabbccdd" + "03").unhex())!!.drops)
        assertNull(Bunker.decodeReplies("0200".unhex()))
        assertNull(Bunker.decodeReplies(v.copyOf(v.size - 1)))
        assertNull(Bunker.decodeReplies(v + bytesOf(0)))
        assertNull(Bunker.decodeReplies(("0000" + "01" + "ce311877aabbccdd" + "03").unhex()))
        assertEquals(Bunker.Replies(false, emptyList()), Bunker.decodeReplies("0000".unhex()))
        assertNull(Bunker.decodeReplies("000100000000".unhex()))
    }

    @Test fun websiteAlreadyCovered() {
        val names = listOf("telstra.com", "my.telstra.com.au")
        assertEquals("my.telstra.com.au", Sites.covering(names, "signon.telstra.com.au"))
        assertEquals("telstra.com", Sites.covering(names, "https://www.Telstra.com/login"))
        assertNull(Sites.covering(names, "bigpond.com"))
        assertEquals("Already covered: my.telstra.com.au covers every telstra.com.au address.", AppChannel.pwAlsoCovered("my.telstra.com.au", "telstra.com.au"))
    }

    // ---- the app channel: tests/app_chan_vector.py

    @Test fun fillRequestAndReport() {
        val fill = AppChannel.request(AppChannel.C_FILL, creds, 1, AppChannel.fillBody("github.com"))
        assertEquals("340102030405060708010000000a6769746875622e636f6d00265b05341089fecfecbf38a64ad8cd9b", fill.hex())
        val reps = AppChannel.reports(fill)
        assertEquals(1, reps.size)
        assertEquals("102900340102030405060708010000000a6769746875622e636f6d00265b05341089fecfecbf38a64ad8cd9b0000000000000000000000000000000000000000", reps[0].hex())
    }

    @Test fun loginAnswerDecrypts() {
        val m = "b301020304050607080100000028d19f4993eeb43c3a8a7c7b42a0f5460751b18c72ecec29f5e994ab94".unhex()
        val a = AppChannel.open(m, creds)
        assertEquals(0xB3, a.rsp); assertEquals(1L, a.ctr)
        val l = AppChannel.parseFill(a.body)
        assertEquals("josh", l.user); assertEquals("secret", l.password)
        val bad = m.copyOf(); bad[14] = (bad[14].toInt() xor 1).toByte()
        try { AppChannel.open(bad, creds); fail("a changed answer must fail the mac") } catch (e: AppChannel.BadMac) {}
    }

    @Test fun unmaccedError() {
        try { AppChannel.open("bf3408".unhex(), creds); fail() } catch (e: AppChannel.Unauthenticated) {
            assertEquals(0x34, e.cmd); assertEquals(0x08, e.status)
        }
    }

    @Test fun timeListOtp() {
        assertEquals("39010203040506070802000000000000006aee4480813ed68562427b5fe1b240e6ed18367a",
            AppChannel.request(AppChannel.C_TIME, creds, 2, AppChannel.timeBody(1794000000)).hex())
        assertEquals("37010203040506070803000000000ccdcd0ca6e038e4d7eca92ee3fa998c03",
            AppChannel.request(AppChannel.C_LIST, creds, 3, AppChannel.listBody(12)).hex())
        val a = AppChannel.open("b7010203040506070804000000ecc2f50768fb54d5011dbb3f7c5ca3ba09c7144bf9e72eae".unhex(), creds)
        assertEquals("0006313233343536", a.body.hex())
        assertEquals("123456", AppChannel.parseOtp(a.body))
        val b = AppChannel.open("b6010203040506070805000000388634416e9c9536a3ea657f23b492b99746e0c4a56aee256fe01d61c8d780474c529226d5f4f5d829a7533c035b23cf96bef1437c149f6bb705e9be7ef3e1164ded441738ed50ca4cb3bcf67698baf4d358".unhex(), creds)
        assertArrayEquals(bytesOf(0x00, 0x40) + ByteArray(64) { it.toByte() }, b.body)
    }

    @Test fun moreOfTheFirmwareVector() {
        assertEquals("3d010203040506070804000000e1ba1514a148fa95d0ddee4d1f549a98", AppChannel.request(AppChannel.C_BUNKER_INFO, creds, 4).hex())
        assertEquals("3e01020304050607080600000005a85500f0d9aa5f1c069a2141a6363b06", AppChannel.request(AppChannel.C_NUDGE_SET, creds, 6, bytesOf(5)).hex())
        assertEquals("3f010203040506070807000000e2db528292da662bd7c2e0c612d3ae27", AppChannel.request(AppChannel.C_VAULT_INFO, creds, 7).hex())
        assertEquals("4301020304050607080d00000001020304050607087fc7edcd1b64d83eb12df19289a38938",
            AppChannel.request(AppChannel.C_SHOW, creds, 13, "0102030405060708".unhex()).hex())
        // LIST with health, flags 0x01
        assertEquals("3701020304050607080e00000000000167a18219d5da569929d634a52bfbbbe5",
            AppChannel.request(AppChannel.C_LIST, creds, 14, AppChannel.listBody(0, health = true)).hex())
        val list = AppChannel.open("b601020304050607080e00000002b396edf7906b9385a098abb9fff8ee6d72aa0d350883dbfe119f2047a923695504395514f56a9c601d534b67a878".unhex(), creds)
        val page = AppChannel.parseList(list.body)
        assertEquals(1, page.entries.size)
        assertEquals(0x47, page.entries[0].health!!.raw)
        assertTrue(page.entries[0].health!!.checked && page.entries[0].health!!.strength == 3)
        // HEALTH: 2 pending, prefix 5BAA6
        assertEquals("4401020304050607080f0000001733c1ddf75832b6f1435b24cbb0e815", AppChannel.request(AppChannel.C_HEALTH, creds, 15).hex())
        val h = AppChannel.parseHealth(AppChannel.open("c001020304050607080f000000bf3c14dc19c3a26044a55adfb243e966c5b5884e7b6a10".unhex(), creds).body)
        assertEquals(2, h.pending); assertEquals(listOf("5BAA6"), h.prefixes)
        // VAULT_INFO: 108 records backed up, dirty
        val vi = AppChannel.parseVaultInfo(AppChannel.open("bc010203040506070807000000004444444444444444444444444444444444444444444444444444444444444444002b11696c0001007661756c742e666176696c6c616b65792e696f1688fa1045838bc1ed5749c086fcc200".unhex(), creds).body)!!
        assertEquals(108, vi.records); assertTrue(vi.dirty); assertEquals("vault.favillakey.io", vi.relay)
        // an authenticated error: S_LOCKED
        val e = AppChannel.open("bf01020304050607080500000005e69f9aa79bc3bb42aec0d09618aa50c4".unhex(), creds)
        assertEquals(0xBF, e.rsp); assertEquals(0x05, e.body.u8(0))
    }

    // ---- the keystream: tests/chan_enc_vector.py and the doc's PW_SAVE vector

    @Test fun keystreamVector() {
        val c = Credentials(k, ByteArray(8) { (0xA0 + it).toByte() })
        val body = ByteArray(70) { ((it * 3) and 0xFF).toByte() }
        assertEquals("289c97061b78466ad8c2970537a5b63c438c78f41323af6ee98479b2e11bb6ee60b97faf633e338d986b004d9d252c8e5a5a90370463bee84f64e09c89069ead992202d63ed6",
            AppChannel.keystream(body, 0xB3, 7, c).hex())
    }

    @Test fun pwSaveIsEncrypted() {
        val c = Credentials(k, ByteArray(8) { (0xA0 + it).toByte() })
        val plain = AppChannel.pwSaveBody(null, "proton.me", "favillakey", "hunter2")
        assertEquals("00000000000000000970726f746f6e2e6d650a666176696c6c616b65790768756e7465723200", plain.hex())
        val req = AppChannel.request(AppChannel.C_PW_SAVE, c, 7, plain)
        assertEquals("2ecc7f5386084dacbafe031c7f0a0a26a881f92d9ac2ea98b02fc77c89b62f713c3a64d57f01", req.copyOfRange(13, req.size - 16).hex())
        // the keep-old flag is one more byte
        assertEquals(plain.size + 1, AppChannel.pwSaveBody(null, "proton.me", "favillakey", "hunter2", flags = 1).size)
        try { AppChannel.pwSaveBody(null, "proton.me", "u", ""); fail("a new entry needs a password") } catch (e: AppChannel.PwFieldProblem) {}
        try { AppChannel.pwSaveBody(null, "proton.me", "u", "a\nb"); fail("control characters are refused") } catch (e: AppChannel.PwFieldProblem) {}
    }

    @Test fun keystreamIndexFromBlock255() {
        // Blocks 0..254 use a one-byte index; block 255 uses 0xFF || i u16 LE.
        val body = ByteArray(32 * 257)
        val ks = AppChannel.keystream(body, 0xB8, 9, creds)
        val ke = hmac(k, "FAVILLA-CHAN-ENC-1".toByteArray())
        val head = bytesOf(0xB8) + creds.clientId + le32(9)
        assertArrayEquals(hmac(ke, head + bytesOf(254)), ks.copyOfRange(254 * 32, 255 * 32))
        assertArrayEquals(hmac(ke, head + bytesOf(0xFF, 0xFF, 0x00)), ks.copyOfRange(255 * 32, 256 * 32))
        assertArrayEquals(hmac(ke, head + bytesOf(0xFF, 0x00, 0x01)), ks.copyOfRange(256 * 32, 257 * 32))
    }

    // ---- reports

    @Test fun reportsAndReassembly() {
        val long = ByteArray(300) { (it and 0xFF).toByte() }
        val rs = AppChannel.reports(long)
        assertEquals(5, rs.size)
        assertTrue(rs.all { it.size == 64 } && rs[1].u8(0) == 0x11 && rs[1].u8(1) == 1)
        val r = AppChannel.Reassembler()
        val got = ArrayList<ByteArray>()
        for (w in AppChannel.writes(long, 2)) got += r.feed(w)
        assertEquals(1, got.size); assertArrayEquals(long, got[0])
        try { AppChannel.Reassembler().feed(rs[0] + rs[2]); fail("a skipped report is refused") } catch (e: AppChannel.ReassemblyFailure) {}
        // the index wraps from 255 to 0
        val big = ByteArray(61 + 62 * 256 + 5) { (it * 7).toByte() }
        val brs = AppChannel.reports(big, AppChannel.MSG_MAX_API)
        assertEquals(255, brs[255].u8(1)); assertEquals(0, brs[256].u8(1)); assertEquals(1, brs[257].u8(1))
        val r2 = AppChannel.Reassembler(AppChannel.MSG_MAX_API)
        val back = brs.flatMap { r2.feed(it) }
        assertArrayEquals(big, back.single())
    }

    // ---- pairing: tests/app_pair_vector.py, byte for byte

    private val extPub = "040217e617f0b6443928278f96999e69a23a4f2c152bdf6d6cdf66e5b80282d4ed194a7debcb97712d2dda3ca85aa8765a56f45fc758599652f2897c65306e5794".unhex()
    private val keyPub = "04d65a93977caa3d1b081852ff57a79e465f1660577304baead505dd3a48589cf350185e895372df6221ea3a137557e473fddb6755f05bd507c3c533fce9c91285".unhex()

    @Test fun pairingVector() {
        val p = Pairing(P256.privateKey(ByteArray(32) { 0x11 }), extPub, ByteArray(16) { (0x30 + it).toByte() })
        assertEquals("20854b2f2a3661f931f55ebc63ad519fcd2a4da9ab460c1ac5aafa054d2cbcebf5", p.commit.hex())
        assertEquals("22" + extPub.hex() + "303132333435363738393a3b3c3d3e3f", p.reveal.hex())
        val d = p.derive("a0".unhex() + keyPub + "a1a2a3a4a5a6a7a8".unhex())
        assertEquals("123bc42d720cc86a8479e8bd7bbc559bdf29049cf8488b8cc543a6b20de16884", d.creds.key.hex())
        assertEquals("a1a2a3a4a5a6a7a8", d.creds.clientId.hex())
        assertEquals("465988", d.code); assertEquals("465 988", AppChannel.spaced(d.code))
        assertEquals(0x00, p.done("a1a1a2a3a4a5a6a7a80000000000f25fd59a50bed1987b5e5dd15c8b68d3".unhex(), d.creds))
        assertEquals("30a1a2a3a4a5a6a7a8010000007de3085ed4b493e255cfa9a3d2a6090c", AppChannel.request(AppChannel.C_HELLO, d.creds, 1).hex())
    }

    @Test fun pairingCommitWithTheOtherNonce() {   // the iPhone app's own vector: nonce 00..0f
        val p = Pairing(P256.privateKey(ByteArray(32) { 0x11 }), extPub, ByteArray(16) { it.toByte() })
        assertEquals("2037f30e77e7bf6bb078fef09cc2d457eb6fc34ab7183fac0e6762f6d3effb2beb", p.commit.hex())
    }

    @Test fun ecdhBothWays() {
        val (aPriv, aPub) = P256.generate()
        val (bPriv, bPub) = P256.generate()
        assertEquals(65, aPub.size)
        assertArrayEquals(P256.shared(aPriv, P256.publicKey(bPub)), P256.shared(bPriv, P256.publicKey(aPub)))
        assertEquals("ccfc261f58193c98ca4ad4a53bbac6f0ee29bc4d48438090446908622ca79af6",
            P256.shared(P256.privateKey(ByteArray(32) { 0x11 }), P256.publicKey(keyPub)).hex())
    }

    // ---- bodies

    @Test fun listRowTypes() {
        fun t(s: String) = bytesOf(s.length) + s.toByteArray()
        val id = "1112131415161718".unhex()
        var b = bytesOf(0x00, 0x00, 0x05, 0x05)
        b += bytesOf(0x00) + t("a.example") + t("u0")
        b += bytesOf(0x01) + t("b.example") + t("u1") + bytesOf(2, 0xAA, 0xBB) + bytesOf(1, 0xCC)
        b += bytesOf(0x02) + t("c.example") + t("u2") + bytesOf(0x47) + id
        b += bytesOf(0x03) + t("d.example") + t("u3") + bytesOf(0x93) + id + le32(1796169600)
        b += bytesOf(0x04) + t("e.example") + t("u4") + bytesOf(0x07) + id + le32(0) + t("my.e.example shop.e.example")
        b += bytesOf(0x01)
        val p = AppChannel.parseList(b)
        assertEquals(5, p.total); assertTrue(p.more)
        assertFalse(p.entries[0].passkey); assertNull(p.entries[0].id)
        assertTrue(p.entries[1].passkey); assertEquals("aabb", p.entries[1].credentialId!!.hex()); assertEquals("cc", p.entries[1].userHandle!!.hex())
        assertEquals(3, p.entries[2].health!!.strength); assertEquals(1, p.entries[2].health!!.origin)
        assertEquals(1796169600L, p.entries[3].updated); assertTrue(p.entries[3].dated); assertTrue(p.entries[3].health!!.hasCode && p.entries[3].health!!.reused)
        assertEquals(listOf("my.e.example", "shop.e.example"), p.entries[4].websites); assertTrue(p.entries[4].sited)
        // aLen 0xFF: the KEY has not learnt the websites
        val q = AppChannel.parseList(bytesOf(0, 0, 1, 1, 0x04) + t("e.example") + t("u") + bytesOf(0) + id + le32(5) + bytesOf(0xFF, 0x00))
        assertNull(q.entries[0].websites); assertTrue(q.entries[0].sited); assertFalse(q.more)
        try { AppChannel.parseList(bytesOf(0x05)); fail() } catch (e: BodyStatus) { assertEquals(5, e.status) }
        try { AppChannel.parseList(b + bytesOf(0)); fail("trailing bytes") } catch (e: BodyMalformed) {}
    }

    @Test fun findPwResultDupGenPwHello() {
        fun t(s: String) = bytesOf(s.length) + s.toByteArray()
        val id = "2122232425262728".unhex()
        val f = AppChannel.parseFind(bytesOf(0x00, 0x02, 0x01, 0x02) + t("example.com") + t("me") + bytesOf(0x43) + id + bytesOf(3))
        assertTrue(f.more && !f.loading); assertEquals(listOf(3), f.scores); assertEquals("example.com", f.hits[0].site)
        val r = AppChannel.parsePwResult(bytesOf(1) + id + bytesOf(0, 3, 0))!!
        assertEquals(1, r.state); assertEquals(3, r.deleted)
        assertEquals(0, AppChannel.parsePwResult(bytesOf(0) + id + bytesOf(0))!!.deleted)
        val d = AppChannel.parseDupCount(bytesOf(0, 4, 0, 1, 0, 2, 1))
        assertEquals(4, d.extras); assertEquals(1, d.choices); assertEquals(258, d.unknown)
        assertEquals("01141 40f0f00".replace(" ", ""), AppChannel.genPwBody().hex())
        assertEquals("Abc-123", AppChannel.parseGenPw(bytesOf(0, 7) + "Abc-123".toByteArray()))
        try { AppChannel.parseGenPw(bytesOf(0x11, 0)); fail() } catch (e: BodyStatus) { assertEquals(0x11, e.status) }
        val h = AppChannel.parseHello(bytesOf(0, 2) + "11ht\u0000\u0000\u0000\u0000".toByteArray() + id)!!
        assertTrue(h.isVault); assertEquals("11ht", h.drop); assertArrayEquals(id, h.pairId)
        assertNull(AppChannel.parseHello(bytesOf(0, 3) + ByteArray(8))!!.pairId)
        assertEquals(17, bytesOf(0x01).let { AppChannel.pwAlsoBody(true, id, "my.example.com")!!.size - 7 })
        assertNull(AppChannel.pwAlsoBody(true, id, "ab")); assertNull(AppChannel.pwMergeBody(id, id))
        assertEquals(41, AppChannel.pwDeleteBody(List(5) { id })!!.size)
        assertEquals(123L, AppChannel.replayFloor(bytesOf(0x09, 123, 0, 0, 0)))
    }

    @Test fun sites() {
        assertEquals("google.com", Sites.family("accounts.google.com"))
        assertEquals("google.com", Sites.family("https://myaccount.google.com/security?x=1"))
        assertEquals("bbc.co.uk", Sites.family("www.bbc.co.uk"))
        assertEquals("192.168.1.9", Sites.family("192.168.1.9"))
        assertEquals("localhost", Sites.family("localhost:8080"))
        assertTrue(Sites.sameFamily("login.example.com", "example.com"))
        assertEquals("example.com", Sites.fromPackage("com.example.android"))
        assertEquals("example.co.uk", Sites.fromPackage("uk.co.example.app"))
        assertNull(Sites.fromPackage("example"))
    }
}
