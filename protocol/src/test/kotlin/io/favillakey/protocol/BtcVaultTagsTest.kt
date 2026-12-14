// BtcVaultTagsTest.kt - a V2 (tagged) quantum vault spend at level 64, byte for
// byte against the KEY's own vector (pqsb_tags.json, the same file as the iPhone
// app's and firmware's vectors_tags.json). The lock with tags: about 20 times
// fewer tries. The sample lock is the public BIP-39 test mnemonic: never funded.
package io.favillakey.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BtcVaultTagsTest {
    private val q: Map<String, Any?> by lazy { MiniJson.obj(javaClass.getResource("/pqsb_tags.json")!!.readText())!! }
    private fun s(k: String) = q[k] as String
    private fun asLong(v: Any?): Long = when (v) { is String -> v.toLong(); is Double -> v.toLong(); else -> error("num") }

    @Suppress("UNCHECKED_CAST")
    @Test fun taggedVaultSpend() {
        val lock = VaultLock.read(s("fvpl_hex").unhex(), setOf(0xC0))
        assertTrue(lock.tagged && lock.version == "V2" && lock.h == 8)
        val f = q["funding"] as Map<String, Any?>
        val prev = (f["txid_internal_hex"] as String).unhex()
        val outs = (q["outputs"] as List<Map<String, Any?>>).map { TxOut(asLong(it["value"]), (it["spk_hex"] as String).unhex()) }
        val sp = VaultSpend.make(lock, prev, asLong(f["vout"]), asLong(f["amount"]), outs)!!
        val want = (q["solution"] as List<Map<String, Any?>>).map { VaultSpend.Pick(asLong(it["entry"]).toInt(), asLong(it["sign"]).toInt()) }

        val found = sp.search(1, 120_000)!!
        assertEquals((q["search_tries"] as Double).toInt(), found.second)
        assertEquals(asLong(q["sequence"]), sp.sequence)
        assertEquals(asLong(q["locktime"]), sp.locktime)
        assertEquals(want, found.first); assertEquals(8, want.size)

        // the three tags are found from the entries alone, and match the vector
        val entries = want.map { it.entry }
        val tags = (q["tags"] as List<Any?>).map { asLong(it).toInt() }
        assertEquals(tags, VaultTags.solve(entries))
        assertTrue(VaultTags.run(entries, tags) != null)
        assertTrue(VaultTags.arrangements(entries, tags) <= VaultTags.cap)

        assertEquals(q["digests_hex"] as List<String>, sp.digests().map { it.hex() })
        assertEquals(s("fvps_v1_hex"), sp.request(want).hex())
        assertEquals(s("record_sha256_hex"), BtcHash.sha256(sp.request(want)).hex())

        val answer = s("fvpw_hex").unhex()
        val items = VaultSpend.items(answer)
        assertEquals(q["witness_hex"] as List<String>, (items + listOf(lock.script)).map { it.hex() })
        assertEquals(s("tx_hex"), sp.transaction(items).hex())
        // every check passes, and reproduces the vector transaction byte for byte
        assertEquals(s("tx_hex"), sp.checked(answer, want).hex())
    }
}
