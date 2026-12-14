// BtcVaultLinkTest.kt - the vault's Nostr link (firmware issue #120): BIP-340,
// NIP-44 v2, NIP-59 gift wraps and the kind 8333 messages, held byte for byte to
// the vault page's own vectors (link_vectors.json, the same file as the iPhone
// app's and firmware's). Test keys only. Mirrors vaultLinkChecks in main.swift.
package io.favillakey.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BtcVaultLinkTest {
    private val L: Map<String, Any?> by lazy { MiniJson.obj(javaClass.getResource("/link_vectors.json")!!.readText())!! }
    private val Q: Map<String, Any?> by lazy { MiniJson.obj(javaClass.getResource("/pqsb.json")!!.readText())!! }
    private fun asLong(v: Any?): Long = when (v) { is String -> v.toLong(); is Double -> v.toLong(); else -> error("num") }

    @Suppress("UNCHECKED_CAST")
    private fun keys() = L["keys"] as Map<String, Map<String, String>>

    @Test fun keysAndLinkCodes() {
        val phone = keys()["phone"]!!; val computer = keys()["computer"]!!
        val phoneSk = phone["sk"]!!.unhex(); val pcSk = computer["sk"]!!.unhex()
        val phonePk = phone["pk"]!!.unhex(); val pcPk = computer["pk"]!!.unhex()
        assertTrue(SchnorrEC.xonly(phoneSk)!!.contentEquals(phonePk) && SchnorrEC.xonly(pcSk)!!.contentEquals(pcPk))
        assertEquals(computer["npub"], VaultLink.npub(pcPk)); assertEquals(phone["npub"], VaultLink.npub(phonePk))
        assertTrue(VaultLink.parse("nostr:" + computer["npub"])!!.contentEquals(pcPk))
        assertTrue(VaultLink.parse(computer["pk"]!!)!!.contentEquals(pcPk))
        assertNull(VaultLink.parse("npub1notacode"))
    }

    @Test @Suppress("UNCHECKED_CAST") fun bip340() {
        for ((i, s) in (L["bip340"] as List<Map<String, String>>).withIndex()) {
            val sk = s["sk"]!!.unhex(); val pk = s["pk"]!!.unhex(); val msg = s["msg"]!!.unhex()
            val aux = s["aux"]!!.unhex(); val sig = s["sig"]!!.unhex()
            assertTrue("pk $i", SchnorrEC.xonly(sk)!!.contentEquals(pk))
            assertEquals("sig $i", sig.hex(), SchnorrEC.schnorrSign(sk, msg, aux)!!.hex())
            assertTrue("verify $i", SchnorrEC.schnorrVerify(pk, msg, sig))
            val bad = sig.copyOf(); bad[63] = (bad[63].toInt() xor 1).toByte()
            assertTrue("bad $i refused", !SchnorrEC.schnorrVerify(pk, msg, bad))
        }
    }

    @Test @Suppress("UNCHECKED_CAST") fun nip44() {
        val phoneSk = keys()["phone"]!!["sk"]!!.unhex(); val pcSk = keys()["computer"]!!["sk"]!!.unhex()
        val phonePk = keys()["phone"]!!["pk"]!!.unhex(); val pcPk = keys()["computer"]!!["pk"]!!.unhex()
        val n44 = L["nip44"] as Map<String, Any?>
        val ck = (n44["conversation_key_phone_computer"] as String).unhex()
        assertTrue(Nip44.conversationKey(phoneSk, pcPk)!!.contentEquals(ck) && Nip44.conversationKey(pcSk, phonePk)!!.contentEquals(ck))
        for (p in n44["payloads"] as List<Map<String, String>>) {
            val name = p["name"]; val nonce = p["nonce"]!!.unhex(); val pt = p["plaintext"]!!; val payload = p["payload"]!!
            assertEquals("encrypt $name", payload, Nip44.encrypt(pt, ck, nonce))
            assertEquals("decrypt $name", pt, Nip44.decrypt(payload, ck))
            assertNull("cut $name", runCatching { Nip44.decrypt(payload.dropLast(4), ck) }.getOrNull())
        }
    }

    @Test @Suppress("UNCHECKED_CAST") fun giftWraps() {
        val phoneSk = keys()["phone"]!!["sk"]!!.unhex(); val pcSk = keys()["computer"]!!["sk"]!!.unhex()
        val phonePk = keys()["phone"]!!["pk"]!!.unhex(); val pcPk = keys()["computer"]!!["pk"]!!.unhex()
        val pending = (L["rules"] as Map<String, Any?>)["pending_job_id"] as String
        for (g in L["gift_wraps"] as List<Map<String, Any?>>) {
            val name = g["name"]
            val ev = LinkEvent.fromMap(g["event"] as Map<String, Any?>)!!
            val to = g["recipient"] as String; val take = g["take"] as Boolean
            assertTrue("id+sig $name", ev.idHolds && ev.signatureHolds)
            if (to == "phone") {
                val got = VaultLink.take(ev, phoneSk, pcPk, pending)
                assertEquals("phone take $name", take, got != null)
                if (take) {
                    val opened = GiftWrap.unwrap(ev, phoneSk)
                    assertEquals(g["content"] as String, opened!!.second.content)
                    assertEquals(pcPk.hex(), opened.first)
                }
            } else {
                val opened = GiftWrap.unwrap(ev, pcSk)
                val fromPhone = opened?.first == phonePk.hex() && opened?.second?.kind == VaultLink.kind
                assertEquals("computer open $name", take, fromPhone)
                if (take) assertEquals(g["content"] as String, opened!!.second.content)
            }
        }
    }

    @Test @Suppress("UNCHECKED_CAST") fun jobAndAnswerOverNostr() {
        val phoneSk = keys()["phone"]!!["sk"]!!.unhex(); val pcSk = keys()["computer"]!!["sk"]!!.unhex()
        val phonePk = keys()["phone"]!!["pk"]!!.unhex(); val pcPk = keys()["computer"]!!["pk"]!!.unhex()
        val pending = (L["rules"] as Map<String, Any?>)["pending_job_id"] as String
        val n44 = L["nip44"] as Map<String, Any?>
        val payloads = n44["payloads"] as List<Map<String, String>>
        val lock = VaultLock.read((Q["fvpl_hex"] as String).unhex(), setOf(64))
        val f = Q["funding"] as Map<String, Any?>
        val prev = (f["txid_internal_hex"] as String).unhex()
        val outs = (Q["outputs"] as List<Map<String, Any?>>).map { TxOut(asLong(it["value"]), (it["spk_hex"] as String).unhex()) }
        val sp = VaultSpend.make(lock, prev, asLong(f["vout"]), asLong(f["amount"]), outs)!!
        // the job message is the page's, byte for byte
        assertEquals(payloads.first { it["name"] == "job" }["plaintext"], VaultLink.jobContent(pending, sp.job()))
        // the answer over Nostr makes the vector's FVPS v2 request byte for byte
        val answerContent = payloads.first { it["name"] == "answer" }["plaintext"]!!
        val ans = (MiniJson.obj(answerContent)!!["ans"] as String).unhex()
        sp.search(1, 120_000)
        val took = sp.taking(ans)
        val made = took.first.request(took.second, (f["tx_hex"] as String).unhex())
        assertEquals(Q["fvps_hex"] as String, made.hex())
        // a wrap made here opens with the computer's key, and only with it
        val w = VaultLink.jobWrap(pending, sp.job(), phoneSk, pcPk, 1_765_000_000)!!
        val opened = GiftWrap.unwrap(w, pcSk)!!
        assertEquals(phonePk.hex(), opened.first)
        assertEquals(VaultLink.kind, opened.second.kind)
        assertEquals(VaultLink.jobContent(pending, sp.job()), opened.second.content)
        assertNull(GiftWrap.unwrap(w, phoneSk))
        assertTrue(w.idHolds && w.signatureHolds && w.tags == listOf(listOf("p", pcPk.hex())) && w.kind == GiftWrap.wrapKind)
    }
}
