// BtcVaultSpendTest.kt - spending a quantum-safe vault at level 64, byte for
// byte against the KEY's own vector (pqsb.json, the same file as the iPhone
// app's). Mirrors vaultSpendChecks in favilla-ios btctests main.swift. The
// sample lock is the public BIP-39 test mnemonic: never funded.
package io.favillakey.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BtcVaultSpendTest {
    private val q: Map<String, Any?> by lazy { MiniJson.obj(javaClass.getResource("/pqsb.json")!!.readText())!! }
    private fun s(k: String) = q[k] as String
    private fun asLong(v: Any?): Long = when (v) { is String -> v.toLong(); is Double -> v.toLong(); else -> error("num") }

    @Suppress("UNCHECKED_CAST")
    private fun build(): Triple<VaultLock, VaultSpend, List<VaultSpend.Pick>> {
        val lock = VaultLock.read(s("fvpl_hex").unhex(), setOf(64))
        val f = q["funding"] as Map<String, Any?>
        val prev = (f["txid_internal_hex"] as String).unhex()
        val outs = (q["outputs"] as List<Map<String, Any?>>).map { TxOut(asLong(it["value"]), (it["spk_hex"] as String).unhex()) }
        val sp = VaultSpend.make(lock, prev, asLong(f["vout"]), asLong(f["amount"]), outs)!!
        val want = (q["solution"] as List<Map<String, Any?>>).map { VaultSpend.Pick(asLong(it["entry"]).toInt(), asLong(it["sign"]).toInt()) }
        return Triple(lock, sp, want)
    }

    private fun captured(f: () -> Unit): VaultSpend.Problem? =
        try { f(); null } catch (e: VaultSpend.Problem) { e }

    @Test fun searchFindsTheVectorSolution() {
        val (_, sp, want) = build()
        val found = sp.search(1, 120_000)!!
        assertEquals((q["search_tries"] as Double).toInt(), found.second)
        assertEquals(asLong(q["sequence"]), sp.sequence)
        assertEquals(asLong(q["locktime"]), sp.locktime)
        assertEquals(want, found.first); assertEquals(9, want.size)
    }

    @Test @Suppress("UNCHECKED_CAST") fun digestsAndRequest() {
        val (_, sp, want) = build()
        sp.search(1, 120_000)
        assertEquals(q["digests_hex"] as List<String>, sp.digests().map { it.hex() })
        assertEquals(s("fvps_v1_hex"), sp.request(want).hex())
        assertEquals(s("record_sha256_hex"), BtcHash.sha256(sp.request(want)).hex())
    }

    @Test fun requestWithDepositAndRefusals() {
        val (lock, sp, want) = build()
        sp.search(1, 120_000)
        val f = q["funding"] as Map<*, *>
        val deposit = (f["tx_hex"] as String).unhex()
        assertEquals(s("fvps_hex"), sp.request(want, deposit).hex())
        assertTrue(sp.isTimely)
        // the request is three parts for the KEY, inside the message cap
        val parts = UREncoder("bytes", URCBOR.Bytes(sp.request(want, deposit)).encoded(), 150)
        assertEquals(3, parts.seqLen)
        assertTrue(URCBOR.Bytes(sp.request(want, deposit)).encoded().size <= VaultSpend.keyMessageMax)
        // another transaction, output, amount
        val dep = deposit.copyOf(); dep[4 + 2 + 1 + 5] = (dep[4 + 2 + 1 + 5].toInt() xor 1).toByte()
        assertTrue(captured { sp.request(want, dep) } is VaultSpend.Problem.DepositId)
        val prev = (f["txid_internal_hex"] as String).unhex()
        @Suppress("UNCHECKED_CAST") val outs = (q["outputs"] as List<Map<String, Any?>>).map { TxOut(asLong(it["value"]), (it["spk_hex"] as String).unhex()) }
        VaultSpend.make(lock, prev, 0, 5000, outs)!!.let { assertTrue(captured { it.request(want, deposit) } is VaultSpend.Problem.DepositOutput) }
        VaultSpend.make(lock, prev, 1, 100_001, outs)!!.let { assertTrue(captured { it.request(want, deposit) } is VaultSpend.Problem.DepositAmount) }
    }

    @Test @Suppress("UNCHECKED_CAST") fun witnessAndTransaction() {
        val (lock, sp, want) = build()
        sp.search(1, 120_000)
        val answer = s("fvpw_hex").unhex()
        val items = VaultSpend.items(answer)
        assertEquals(q["witness_hex"] as List<String>, (items + listOf(lock.script)).map { it.hex() })
        assertEquals(s("tx_hex"), sp.transaction(items).hex())
    }

    @Test fun keptRequestReadsBack() {
        val (lock, sp, want) = build()
        sp.search(1, 120_000)
        val f = q["funding"] as Map<*, *>
        val deposit = (f["tx_hex"] as String).unhex()
        val v2 = sp.request(want, deposit)
        val kept = VaultSpend.read(lock, v2)!!
        assertEquals(sp.request(want).hex(), kept.first.request(want).hex())
        assertEquals(sp.digests().map { it.hex() }, kept.first.digests().map { it.hex() })
        assertEquals(want, kept.second)
        assertEquals(deposit.hex(), kept.third!!.hex())
        // a request without sequence bit 31, or with a far locktime, is not taken
        val noBit = sp.request(want); noBit[89] = (noBit[89].toInt() and 0x7f).toByte()
        assertNull(VaultSpend.read(lock, noBit))
        val far = sp.request(want); far[93] = 0x7f
        assertNull(VaultSpend.read(lock, far))
    }

    @Test @Suppress("UNCHECKED_CAST") fun vsizeIsTightUpperBound() {
        val (lock, sp, _) = build()
        val outs = (q["outputs"] as List<Map<String, Any?>>).map { TxOut(asLong(it["value"]), (it["spk_hex"] as String).unhex()) }
        val e = sp.transaction(emptyList()).size
        val nw = e - 2 - 2 - lock.script.size - 3
        val weight = 4 * nw + 2 + s("tx_hex").unhex().size - nw
        val real = (weight + 3) / 4
        val guess = VaultSpend.vsize(lock, outs)
        assertTrue("$guess for $real", guess >= real && guess - real <= 2)
    }

    @Test fun kernelSieve() {
        val (_, sp, _) = build()
        sp.search(1, 120_000)
        val kernel = sp.kernel()
        var exact = 0; var sieve = 0; var missed = 0
        val around = if (sp.locktime - VaultSpend.locktimeStart > 30_000) sp.locktime - VaultSpend.locktimeStart - 30_000 else 0L
        for (k in around until around + 40_000) {
            val lt = VaultSpend.locktimeStart + k
            val e = if (k % 16 == 0L || lt == sp.locktime) sp.passesExactly(lt) else false
            val s = kernel.passes(lt.toUInt())
            if (e) { exact += 1; if (!s) missed += 1 }
            if (s) sieve += 1
        }
        assertTrue(kernel.passes(sp.locktime.toUInt()) && sp.passesExactly(sp.locktime))
        assertTrue("nothing exact lost ($exact checked)", missed == 0 && exact > 0)
        assertTrue("sieve tight ($sieve of 40000)", sieve in 1 until 2_000)
    }

    @Test fun checkedPassesAndCatchesEveryWrongAnswer() {
        val (lock, sp, want) = build()
        sp.search(1, 120_000)
        val answer = s("fvpw_hex").unhex()
        assertEquals(s("tx_hex"), sp.checked(answer, want).hex())
        // a changed co-signature, T, opening; a short answer; other picks; another transaction
        var b = answer.copyOf(); b[6 + 1 + 40] = (b[6 + 1 + 40].toInt() xor 1).toByte()
        assertTrue(captured { sp.checked(b, want) } is VaultSpend.Problem.Cosignature)
        b = answer.copyOf(); b[6 + 72 + 1 + 30] = (b[6 + 72 + 1 + 30].toInt() xor 1).toByte()
        (captured { sp.checked(b, want) } as? VaultSpend.Problem.Signature).let { assertTrue(it != null && it.i == 8) }
        b = answer.copyOf(); b[6 + 72 + 60 + 34 + 1 + 20] = (b[6 + 72 + 60 + 34 + 1 + 20].toInt() xor 1).toByte()
        (captured { sp.checked(b, want) } as? VaultSpend.Problem.Opening).let { assertTrue(it != null && it.i == 8) }
        assertTrue(captured { sp.checked(answer.copyOf(answer.size - 1), want) } is VaultSpend.Problem.Shape)
        val other = want.toMutableList().also { val t = it[0]; it[0] = it[1]; it[1] = t }
        assertNotNull(captured { sp.checked(answer, other) })
    }

    @Test fun searchOnAnotherComputer() {
        val (lock, sp, want) = build()
        sp.search(1, 120_000)
        val f = q["funding"] as Map<*, *>
        val prev = (f["txid_internal_hex"] as String).unhex()
        @Suppress("UNCHECKED_CAST") val outs = (q["outputs"] as List<Map<String, Any?>>).map { TxOut(asLong(it["value"]), (it["spk_hex"] as String).unhex()) }
        val fresh = VaultSpend.make(lock, prev, sp.vout, sp.amount, outs)!!
        val job = fresh.job()
        val back = VaultSpend.readJob(job, setOf(64))!!
        assertEquals(s("fvpl_hex"), back.lock.serialized.hex())
        assertTrue(back.prev.contentEquals(prev) && back.vout == sp.vout && back.amount == sp.amount)
        assertEquals(outs.map { it.script.hex() }, back.outputs.map { it.script.hex() })
        assertEquals(outs.map { it.value }, back.outputs.map { it.value })
        assertNull(VaultSpend.readJob(job))                      // default levels (a KEY's) reject level 64
        assertNull(VaultSpend.readJob(job.copyOf(job.size - 1), setOf(64)))
        back.sequence = sp.sequence; back.locktime = sp.locktime
        val reply = back.searchAnswer(want)
        assertEquals(35, reply.size)
        val took = fresh.taking(reply)
        assertEquals(want, took.second)
        assertTrue(took.first.sequence == sp.sequence && took.first.locktime == sp.locktime)
        val fundingTx = (f["tx_hex"] as String).unhex()
        assertEquals(s("fvps_hex"), took.first.request(took.second, fundingTx).hex())
        // each kind of wrong search answer is refused
        fun refused(why: Class<*>, on: VaultSpend = fresh, change: (ByteArray) -> Unit) {
            val r = reply.copyOf(); change(r)
            val got = try { on.taking(r); null } catch (e: VaultSpend.Problem) { e }
            assertTrue("expected ${why.simpleName}, got $got", why.isInstance(got))
        }
        refused(VaultSpend.Problem.OtherPicks::class.java) { it[17] = (((it[17].toInt() and 0xff) + 1) % 79).toByte() }
        refused(VaultSpend.Problem.OtherPicks::class.java) { it[18] = (it[18].toInt() xor 1).toByte() }
        refused(VaultSpend.Problem.DoesNotOpen::class.java) { it[13] = (it[13].toInt() xor 1).toByte() }
        refused(VaultSpend.Problem.OtherVault::class.java) { it[5] = (it[5].toInt() xor 1).toByte() }
        refused(VaultSpend.Problem.TimeLocked::class.java) { it[12] = (it[12].toInt() and 0x7f).toByte() }
        refused(VaultSpend.Problem.TimeLocked::class.java) { it[13] = 0; it[14] = 0; it[15] = 0; it[16] = 0 }
        refused(VaultSpend.Problem.NewerSearchAnswer::class.java) { it[4] = 2 }
        refused(VaultSpend.Problem.NotASearchAnswer::class.java) { it[18] = 2 }
        val shifted = listOf(TxOut(outs[0].value - 1, outs[0].script), TxOut(outs[1].value + 1, outs[1].script))
        refused(VaultSpend.Problem.DoesNotOpen::class.java, on = VaultSpend.make(lock, prev, sp.vout, sp.amount, shifted)!!) {}
    }
}
