// BtcSpendTest.kt - Spend (coin selection, fee, send-all, RBF bump) and Sync
// (WalletView, scan, exposed keys, fee rates) against the shared btc.json
// vectors and a pretend Electrum server. Mirrors favilla-ios btctests main.swift.
package io.favillakey.protocol

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BtcSpendTest {
    private val json: String by lazy { javaClass.getResource("/btc.json")!!.readText() }
    private fun str(key: String) = Regex("\"$key\"\\s*:\\s*\"([^\"]*)\"").find(json)!!.groupValues[1]
    private fun arr(key: String): List<String> {
        val body = Regex("\"$key\"\\s*:\\s*\\[([^\\]]*)\\]").find(json)!!.groupValues[1]
        return Regex("\"([^\"]*)\"").findAll(body).map { it.groupValues[1] }.toList()
    }

    private val single = Descriptor.parse(str("single"))!!
    private val multi = Descriptor.parse(str("multi"))!!
    private val fund = arr("fund").map { it.unhex() }
    private val fundId = arr("fund_txid")
    private val payTo = "bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t4"       // BIP-173's example address

    private val coinsSingle get() = listOf(
        Coin(fundId[0], 1, 150_000, false, 0, 800_000, fund[0]),
        Coin(fundId[1], 1, 90_000, false, 2, 800_001, fund[1]),
    )
    private val coinsMulti get() = listOf(Coin(fundId[2], 1, 500_000, false, 1, 800_002, fund[2]))

    private fun spendProblem(f: () -> Unit): SpendProblem? =
        try { f(); null } catch (e: SpendProblem) { e }

    @Test fun singleSigPayment() {
        val sp = Spend.make(single, coinsSingle, listOf(Spend.Payment(payTo, 200_000)), 5.0, 3)
        assertEquals(2, sp.inputs.size)
        assertTrue(sp.changeValue > 0)
        assertEquals(240_000L - 200_000 - sp.fee, sp.changeValue)
        assertTrue("each input carries UTXO, one derivation of depth 5, previous tx",
            sp.psbt.inputs.all { it.derivations.size == 1 && it.derivations[0].path.size == 5 && it.witnessUtxo != null && it.previousTx != null })
        assertEquals("change output says change address 3", listOf(1L, 3L), sp.psbt.outputs.last().derivations[0].path.takeLast(2))
        // fee rate lands within a sat/vB of what was asked, on the estimated size
        assertTrue(Math.abs(sp.fee.toDouble() / sp.vsize - 5) < 1)
        // PSBT round-trips through serialization
        assertEquals(sp.psbt.serialized().hex(), PSBT.parse(sp.psbt.serialized())!!.serialized().hex())
    }

    @Test fun multisigPayment() {
        val mp = Spend.make(multi, coinsMulti, listOf(Spend.Payment(payTo, 120_000)), 8.0, 0)
        assertEquals(3, mp.psbt.inputs[0].derivations.size)
        assertNotNull(mp.psbt.inputs[0].witnessScript)
        assertNotNull(mp.psbt.outputs.last().witnessScript)
        assertTrue(Math.abs(mp.fee.toDouble() / mp.vsize - 8) < 1)
    }

    @Test fun refusals() {
        assertTrue(spendProblem { Spend.make(single, coinsSingle, listOf(Spend.Payment(payTo, 240_000)), 5.0, 0) } is SpendProblem.NotEnough)
        assertTrue(spendProblem { Spend.make(single, coinsSingle, listOf(Spend.Payment("bc1qnotanaddress", 1000)), 5.0, 0) } is SpendProblem.BadAddress)
        assertTrue(spendProblem { Spend.make(single, coinsSingle, listOf(Spend.Payment(payTo, 100)), 5.0, 0) } is SpendProblem.Dust)
        assertTrue(spendProblem { Spend.make(single, coinsSingle, listOf(Spend.Payment(payTo, 20_000)), 400.0, 0) } is SpendProblem.FeeTooHigh)
        val nine = (0 until 9).map { Coin("%064x".format(it + 1), 0, 10_000, false, it.toLong()) }
        assertTrue(spendProblem { Spend.make(single, nine, listOf(Spend.Payment(payTo, 85_000)), 1.0, 0) } is SpendProblem.TooManyInputs)
    }

    @Test fun sendAll() {
        val all = Spend.make(single, coinsSingle, listOf(Spend.Payment(payTo, 0)), 5.0, 0, sendAll = true)
        assertEquals(0L, all.changeValue)
        assertEquals(1, all.psbt.tx.outputs.size)
        assertEquals(240_000L - all.fee, all.psbt.tx.outputs[0].value)
    }

    // A pretend Electrum server holding the three funding transactions and, later, a spend of the first.
    private class FakeServer : ElectrumTransport {
        val txs = HashMap<String, Pair<ByteArray, Int>>()
        val calls = ArrayList<String>()
        val sent = ArrayList<String>()
        override suspend fun call(method: String, params: List<Any?>): Any? {
            calls.add(method)
            return when (method) {
                "server.version" -> listOf("Fake 1.0", "1.4")
                "blockchain.headers.subscribe" -> mapOf("height" to 800_010, "hex" to "")
                "blockchain.scripthash.get_history" -> {
                    val want = params[0] as? String ?: ""
                    val out = ArrayList<Map<String, Any?>>()
                    for ((id, e) in txs) {
                        val t = BitcoinTx.parse(e.first) ?: continue
                        var touches = t.outputs.any { Script.electrumHash(it.script) == want }
                        for (i in t.inputs) {
                            val p = txs[i.prevTxidHex]?.let { BitcoinTx.parse(it.first) }
                            if (p != null && i.vout < p.outputs.size && Script.electrumHash(p.outputs[i.vout.toInt()].script) == want) touches = true
                        }
                        if (touches) out.add(mapOf("tx_hash" to id, "height" to e.second))
                    }
                    out
                }
                "blockchain.transaction.get" -> txs[params[0] as? String ?: ""]?.first?.hex() ?: throw ElectrumFailure("no such transaction")
                "blockchain.block.header" -> {
                    val h = ByteArray(80); val t = 1_790_000_000 + (params[0] as? Int ?: 0)
                    for (i in 0 until 4) h[68 + i] = ((t shr (8 * i)) and 0xFF).toByte()
                    h.hex()
                }
                "blockchain.estimatefee" -> when (params[0] as? Int ?: 0) { 1 -> 0.00012; 144 -> -1.0; else -> 0.00003 }
                "blockchain.transaction.broadcast" -> { val hex = params[0] as? String ?: ""; sent.add(hex); BitcoinTx.parse(hex.unhex())?.txid ?: "" }
                else -> throw ElectrumFailure("unknown method")
            }
        }
    }

    @Test fun syncAndWalletView() = runBlocking {
        val server = FakeServer()
        server.txs[fundId[0]] = fund[0] to 800_000
        server.txs[fundId[1]] = fund[1] to 800_001
        server.txs[fundId[2]] = fund[2] to 0
        val data = WalletData()
        WalletSync.handshake(server)
        WalletSync.sync(single, data, server, now = 1)
        val view = WalletView(single, data)
        assertEquals(240_000L, view.balance)
        assertEquals(2, view.coins.size)
        assertEquals(2, view.rows.size)
        assertEquals(0L, view.unconfirmed)
        assertEquals(3L, view.nextReceive)
        assertEquals(0L, view.nextChange)
        assertEquals(10, view.rows.first().confirmations)
        assertEquals(1_790_800_001, view.rows.first().time)
        assertEquals(90_000L, view.rows.first().delta)
        assertTrue(view.coins.all { it.previousTx != null })
        // the scan stops 20 unused addresses after the last used one (23 receive + 20 change)
        assertEquals(43, server.calls.count { it == "blockchain.scripthash.get_history" })
        // the synced coins make the same payment as the hand-built ones
        val sp = Spend.make(single, coinsSingle, listOf(Spend.Payment(payTo, 200_000)), 5.0, 3)
        val again = Spend.make(single, view.coins, listOf(Spend.Payment(payTo, 200_000)), 5.0, 3)
        assertEquals(sp.psbt.serialized().hex(), again.psbt.serialized().hex())
        // a multisig wallet sees only its own unconfirmed coin
        val md = WalletData(); WalletSync.sync(multi, md, server, now = 1)
        val mv = WalletView(multi, md)
        assertEquals(500_000L, mv.balance); assertEquals(500_000L, mv.unconfirmed)
        assertEquals(0, mv.rows.first().height); assertEquals(2L, mv.nextReceive)
        // fee estimates: BTC/kB to sat/vB, gaps filled, never rising with patience
        assertEquals(listOf(12.0, 3.0, 3.0, 3.0), WalletSync.feeRates(server))
    }

    @Test fun liarIsRefused() = runBlocking {
        val liar = FakeServer(); liar.txs[fundId[0]] = fund[1] to 800_000   // wrong id for this raw
        val ld = WalletData()
        var refused = false
        try { WalletSync.sync(single, ld, liar, now = 1) } catch (e: ElectrumFailure) { refused = true }
        assertTrue(refused); assertTrue(ld.txs.isEmpty())
    }

    @Test fun exposedKeysAndSweep() = runBlocking {
        val server = FakeServer()
        server.txs[fundId[0]] = fund[0] to 800_000
        server.txs[fundId[1]] = fund[1] to 800_001
        val data = WalletData()
        WalletSync.sync(single, data, server, now = 1)
        val sp = Spend.make(single, coinsSingle, listOf(Spend.Payment(payTo, 200_000)), 5.0, 3)
        val spent = sp.psbt.tx
        for (k in spent.inputs.indices) spent.inputs[k].witness = mutableListOf(byteArrayOf(1), byteArrayOf(2))
        server.txs[spent.txid] = spent.serialized() to 0
        WalletSync.sync(single, data, server, now = 2)
        var view = WalletView(single, data)
        assertEquals(sp.changeValue, view.balance)
        assertEquals(1, view.coins.size); assertTrue(view.coins[0].change); assertEquals(3L, view.coins[0].index)
        assertEquals(setOf("0/0", "0/2"), view.spentFrom)
        assertTrue(view.exposedCoins.isEmpty() && !view.coins[0].exposed)
        assertEquals(4L, view.nextChange)
        // a payment to an address already spent from is an exposed coin
        val late = BitcoinTx()
        late.inputs.add(TxIn(ByteArray(32) { 7 }, 0))
        late.outputs.add(TxOut(70_000, single.scriptPubKey(false, 0)!!))
        late.outputs.add(TxOut(30_000, single.scriptPubKey(false, 5)!!))
        server.txs[late.txid] = late.serialized() to 800_005
        WalletSync.sync(single, data, server, now = 3)
        view = WalletView(single, data)
        assertEquals(3, view.coins.size)
        assertEquals(1, view.exposedCoins.size)
        assertEquals(70_000L, view.exposedCoins.first().value)
        assertEquals(0L, view.exposedCoins.first().index)
        assertTrue(view.isSpentFrom(false, 0) && !view.isSpentFrom(false, 5) && !view.isSpentFrom(true, 3))
        // the exposed coin moves whole to the next fresh address
        val sweep = Spend.make(single, view.exposedCoins, listOf(Spend.Payment(single.address(false, view.nextReceive)!!, 0)), 2.0, view.nextChange, sendAll = true)
        assertEquals(1, sweep.inputs.size); assertEquals(0L, sweep.changeValue)
        assertEquals(1, sweep.psbt.tx.outputs.size)
        assertEquals(70_000L, sweep.psbt.tx.outputs[0].value + sweep.fee)
    }

    @Test fun bumpFee() {
        val first = Spend.make(single, coinsSingle, listOf(Spend.Payment(payTo, 200_000)), 1.0, 3)
        val data = WalletData()
        data.txs[fundId[0]] = WalletData.StoredTx(fund[0].hex(), 800_000)
        data.txs[fundId[1]] = WalletData.StoredTx(fund[1].hex(), 800_001)
        data.receiveUsed = 3; data.changeUsed = 4
        val waiting = first.psbt.tx
        data.txs[waiting.txid] = WalletData.StoredTx(waiting.serialized().hex(), 0)
        val s = Spend.stuck(single, data, waiting.txid)!!
        assertEquals(first.fee, s.fee); assertEquals(2, s.inputs.size)
        assertEquals(1, s.changeAt); assertEquals(3L, s.changeIndex)
        assertNull("a payment in a block cannot be bumped", Spend.stuck(single, data, fundId[0]))
        assertNull("a payment whose inputs are not this wallet's cannot be bumped", Spend.stuck(multi, data, waiting.txid))
        // a payment that did not signal replacement cannot be bumped
        val sealed = BitcoinTx().also { it.version = waiting.version; it.locktime = waiting.locktime }
        for (i in waiting.inputs) sealed.inputs.add(TxIn(i.prevTxid, i.vout, i.scriptSig, 0xFFFFFFFFL))
        sealed.outputs.addAll(waiting.outputs)
        val finalData = data.copy(txs = HashMap(data.txs)); finalData.txs.remove(waiting.txid)
        finalData.txs[sealed.txid] = WalletData.StoredTx(sealed.serialized().hex(), 0)
        assertNull(Spend.stuck(single, finalData, sealed.txid))

        // 1. the extra fee comes out of the change
        val b = Spend.bump(single, s, emptyList(), 12.0, 4)
        val newTx = b.spend.psbt.tx
        assertEquals(waiting.inputs.map { "${it.prevTxidHex}:${it.vout}" }, newTx.inputs.map { "${it.prevTxidHex}:${it.vout}" })
        assertEquals(2, newTx.outputs.size)
        assertEquals(waiting.outputs[0].value, newTx.outputs[0].value)
        assertEquals(waiting.outputs[0].script.hex(), newTx.outputs[0].script.hex())
        assertEquals(waiting.outputs[1].script.hex(), newTx.outputs[1].script.hex())
        assertEquals(b.spend.fee - s.fee, waiting.outputs[1].value - newTx.outputs[1].value)
        assertTrue("BIP-125 rule 4", b.spend.fee >= s.fee + b.spend.vsize)
        assertTrue(b.spend.fee > s.fee && b.spend.fee.toDouble() / b.spend.vsize > s.rate)
        assertTrue(newTx.inputs.all { it.sequence == 0xFFFFFFFDL } && !b.droppedChange && b.added == 0)
        assertTrue(b.spend.psbt.inputs.all { it.witnessUtxo != null && it.derivations.isNotEmpty() } && b.spend.psbt.outputs[1].derivations.isNotEmpty())
        assertTrue(newTx.txid != waiting.txid)
        // 2. the old rate again is refused, with the least that would do
        val p = spendProblem { Spend.bump(single, s, emptyList(), 1.0, 4) }
        assertTrue(p is SpendProblem.BumpTooLow && p.atLeast == s.rate.toInt() + 1)
    }

    @Test fun amounts() {
        assertEquals("0.00150000", Amount.btc(150_000))
        assertEquals("1 234 567", Amount.sats(1_234_567))
        assertEquals("999", Amount.sats(999))
        assertEquals(150_000L, Amount.parseBTC("0.0015"))
        assertEquals(100_000_000L, Amount.parseBTC("1"))
        assertEquals(50_000_000L, Amount.parseBTC("0,5"))
        assertNull(Amount.parseBTC("0.000000001"))
        assertNull(Amount.parseBTC("abc"))
        assertEquals(50_000_000L, Amount.parseBTC(".5"))
    }
}
