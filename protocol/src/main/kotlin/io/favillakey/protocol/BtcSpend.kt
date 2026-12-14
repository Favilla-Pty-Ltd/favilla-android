// BtcSpend.kt - making a payment: which coins to spend, what it costs, and the
// PSBT for the signer. Coins are chosen by the owner (coin control) or by the
// wallet (largest first, as few inputs as possible: the KEY takes 8 at most).
// Twin of favilla-ios BitcoinCore/Sources/FavillaBitcoin/Spend.swift.
package io.favillakey.protocol

import kotlin.math.ceil
import kotlin.math.max

/** A coin the wallet can spend. */
data class Coin(
    val txid: String,            // as people read it
    val vout: Long,
    val value: Long,
    val change: Boolean,
    val index: Long,
    val height: Int = 0,         // 0 while unconfirmed
    val previousTx: ByteArray? = null,  // the whole transaction that made it, when the wallet has it
    /** The coin sits on an address the wallet has already spent from, so the public key behind it
     *  (every cosigner's, in a multisig) is on the chain. Set by WalletView; a hand-made coin is not marked. */
    var exposed: Boolean = false,
) {
    val id: String get() = "$txid:$vout"

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Coin) return false
        return txid == other.txid && vout == other.vout && value == other.value &&
            change == other.change && index == other.index && height == other.height && exposed == other.exposed
    }
    override fun hashCode(): Int = id.hashCode()
}

sealed class SpendProblem(val text: String) : Exception(text) {
    object BadAddress : SpendProblem("That isn't a Bitcoin address this wallet can pay.")
    object NothingToSend : SpendProblem("Enter an amount.")
    object Dust : SpendProblem("That amount is too small to send (under 546 sats).")
    class NotEnough(val short: Long) : SpendProblem("Not enough in the chosen coins: $short sats short with the fee.")
    object TooManyInputs : SpendProblem("This payment needs more than 8 coins, and the KEY signs 8 at most. Send a smaller amount first, or pick larger coins.")
    object TooManyOutputs : SpendProblem("The KEY signs 8 outputs at most.")
    object FeeTooHigh : SpendProblem("The fee would be more than a tenth of the payment. Lower the fee rate, or tick the box to allow it.")
    /** An address-only wallet has no unused change address left on this phone. */
    object NeedAddresses : SpendProblem("This iPhone has no unused change address left for this wallet. Fetch the next batch of addresses from the KEY, then send again.")
    /** A replacement must pay a higher rate than the transaction it replaces (and at least 1 sat/vB more in all). */
    class BumpTooLow(val atLeast: Int) : SpendProblem("A replacement has to pay more than the one it replaces. Choose $atLeast sat/vB or more.")
}

class Spend(
    val psbt: PSBT,
    val fee: Long,
    val vsize: Int,
    val inputs: List<Coin>,
    val changeValue: Long,         // 0 when there is no change output
    val changeIndex: Long?,
) {
    data class Payment(val address: String, val amount: Long)

    /** One of the wallet's own payments still waiting for a block, as a replacement needs to know it. */
    data class Stuck(
        val txid: String,
        val tx: BitcoinTx,
        val inputs: List<Coin>,           // in the transaction's order
        val changeAt: Int?,               // which output is the wallet's change, if any
        val changeIndex: Long?,
        val fee: Long,
        val vsize: Int,
    ) {
        val rate: Double get() = fee.toDouble() / max(1, vsize).toDouble()
    }

    /** The KEY's reader takes 32 frames. If the PSBT with the previous transactions in it is too long for that,
     *  they are left out (the KEY then shows the amounts as claimed, not proven). */
    fun fitForQR(maxFragment: Int = 150, maxFrames: Int = 32) {
        if (psbt.serialized().size + 8 <= maxFragment * maxFrames) return
        for (k in psbt.inputs.indices) psbt.inputs[k].previousTx = null
    }

    companion object {
        const val DUST = 546L

        /** Virtual size of one input and one output of this wallet, and of a payment output, for the fee. */
        internal fun inputVsize(d: Descriptor): Double = when (val k = d.kind) {
            Descriptor.Kind.Wpkh, Descriptor.Kind.AddressOnly -> 68.0
            Descriptor.Kind.Vault -> 1020.0          // a vault is spent by its own flow, not this one
            is Descriptor.Kind.WshSortedMulti -> {
                // 41 non-witness bytes; witness: count, empty, m signatures (73 each), the script (1 + 34n + 2 with its length prefix)
                val n = d.keys.size
                val witness = 1 + 1 + k.m * 73 + (3 + 34 * n + 3)
                41 + witness.toDouble() / 4
            }
        }
        internal fun outputVsize(script: ByteArray): Double = (8 + 1 + script.size).toDouble()

        /** Build the payment. `coins` are the ones allowed (all of the wallet's, or the owner's pick);
         *  with `sendAll` every one of them is spent and the amount is what is left after the fee. */
        fun make(
            d: Descriptor, coins: List<Coin>, payments: List<Payment>, feeRate: Double, changeIndex: Long,
            sendAll: Boolean = false, allowHighFee: Boolean = false, includePreviousTx: Boolean = true,
        ): Spend {
            if (payments.isEmpty() || d.isVault) throw SpendProblem.NothingToSend  // a vault is not spent with a PSBT
            val outs = ArrayList<TxOut>()
            for (p in payments) {
                val spk = Script.scriptPubKey(p.address, d.network) ?: throw SpendProblem.BadAddress
                outs.add(TxOut(p.amount, spk))
            }
            // With everything sent there is no change, so a wallet that has run out of change addresses can still do that.
            val changeScript = d.scriptPubKey(true, changeIndex) ?: (if (sendAll) ByteArray(22) else null)
                ?: throw (if (d.isAddressOnly) SpendProblem.NeedAddresses else SpendProblem.BadAddress)
            val rate = max(1.0, feeRate)
            val base = 10.5 + outs.sumOf { outputVsize(it.script) }
            val inV = inputVsize(d); val chV = outputVsize(changeScript)
            fun fee(n: Int, change: Boolean): Long = ceil(rate * (base + n * inV + (if (change) chV else 0.0))).toLong()

            var chosen = ArrayList<Coin>(); var change = 0L
            if (sendAll) {
                chosen = ArrayList(coins)
                if (chosen.isEmpty()) throw SpendProblem.NotEnough(0)
                if (chosen.size > PSBT.LIMIT_INPUTS) throw SpendProblem.TooManyInputs
                val total = chosen.sumOf { it.value }; val f = fee(chosen.size, false)
                val others = outs.dropLast(1).sumOf { it.value }
                if (total <= f + others + DUST) throw SpendProblem.NotEnough(f + others + DUST - total)
                val last = outs.removeAt(outs.size - 1)
                outs.add(TxOut(total - f - others, last.script))
            } else {
                if (!outs.all { it.value > 0 }) throw SpendProblem.NothingToSend
                if (!outs.all { it.value >= DUST }) throw SpendProblem.Dust
                val target = outs.sumOf { it.value }
                var total = 0L; var done = false
                // Confirmed coins first, largest first: the fewest inputs.
                val sorted = coins.sortedWith(
                    compareByDescending<Coin> { if (it.height > 0) 1 else 0 }.thenByDescending { it.value })
                for (c in sorted) {
                    chosen.add(c); total += c.value
                    val withChange = fee(chosen.size, true); val without = fee(chosen.size, false)
                    if (total >= target + withChange + DUST) { change = total - target - withChange; done = true; break }
                    if (total >= target + without) { change = 0; done = true; break }  // the little left over goes to the fee
                }
                if (!done) {
                    val need = target + fee(max(1, chosen.size), false)
                    throw SpendProblem.NotEnough(if (need > total) need - total else 0)
                }
                if (chosen.size > PSBT.LIMIT_INPUTS) throw SpendProblem.TooManyInputs
            }
            if (change > 0) outs.add(TxOut(change, changeScript))
            if (outs.size > PSBT.LIMIT_OUTPUTS) throw SpendProblem.TooManyOutputs

            // Inputs in a fixed order (BIP-69 style) so the same payment always makes the same transaction.
            chosen.sortWith(compareBy({ it.txid }, { it.vout }))
            val p = assemble(d, chosen, outs, if (change > 0) outs.size - 1 else null, changeIndex, includePreviousTx)
            val totalIn = chosen.sumOf { it.value }; val totalOut = outs.sumOf { it.value }
            val paid = totalIn - totalOut
            val sent = totalOut - change
            if (!allowHighFee && paid > sent / 10 && paid > 2000) throw SpendProblem.FeeTooHigh
            val vsize = ceil(base + chosen.size * inV + (if (change > 0) chV else 0.0)).toInt()
            return Spend(p, paid, vsize, chosen, change, if (change > 0) changeIndex else null)
        }

        /** The PSBT for these inputs, in this order, and these outputs: what the KEY needs to know each input and the
         *  change as its own (the script, the keys' paths, or for an address-only wallet the KEY's hint). */
        internal fun assemble(d: Descriptor, chosen: List<Coin>, outs: List<TxOut>, changeAt: Int?, changeIndex: Long, includePreviousTx: Boolean): PSBT {
            val tx = BitcoinTx()
            for (c in chosen) {
                val id = runCatching { c.txid.unhex() }.getOrNull()
                if (id == null || id.size != 32) throw SpendProblem.BadAddress
                tx.inputs.add(TxIn(id.reversedArray(), c.vout))
            }
            tx.outputs.addAll(outs)
            val p = PSBT.create(tx)
            fun derivations(change: Boolean, index: Long): List<PSBT.Derivation> =
                (d.derived(change, index) ?: emptyList()).map {
                    PSBT.Derivation(it.first, it.second.fingerprint, it.second.path + listOf(if (change) 1L else 0L, index))
                }
            for ((k, c) in chosen.withIndex()) {
                val spk = d.scriptPubKey(c.change, c.index) ?: throw SpendProblem.BadAddress
                p.inputs[k].witnessUtxo = TxOut(c.value, spk)
                p.inputs[k].witnessScript = d.witnessScript(c.change, c.index)
                p.inputs[k].derivations.addAll(derivations(c.change, c.index))
                // No public key to key a derivation with: the KEY is pointed at the address instead, and derives it itself.
                if (d.isAddressOnly) p.inputs[k].hint = FavillaHint.value(d.fingerprint, c.change, c.index)
                if (includePreviousTx) p.inputs[k].previousTx = c.previousTx
            }
            if (changeAt != null) {
                p.outputs[changeAt].witnessScript = d.witnessScript(true, changeIndex)
                p.outputs[changeAt].derivations.addAll(derivations(true, changeIndex))
                if (d.isAddressOnly) p.outputs[changeAt].hint = FavillaHint.value(d.fingerprint, true, changeIndex)
            }
            return p
        }

        // MARK: Bump fee (replace-by-fee, firmware issue #117)

        /** The waiting payment `txid`, if it can be replaced: not in a block, every input the wallet's own, replacement
         *  signalled (BIP-125), and nothing of the wallet's spending its outputs yet. Null otherwise. */
        fun stuck(d: Descriptor, data: WalletData, txid: String): Stuck? {
            if (d.isVault) return null
            val st = data.txs[txid] ?: return null
            if (st.height != 0) return null
            val raw = runCatching { st.raw.unhex() }.getOrNull() ?: return null
            val tx = BitcoinTx.parse(raw) ?: return null
            if (tx.inputs.isEmpty() || tx.inputs.none { it.sequence < 0xFFFFFFFEL }) return null
            val mine = HashMap<String, Pair<Boolean, Long>>()
            for (change in listOf(false, true)) {
                for (i in WalletSync.indices(d, data, change)) {
                    d.scriptPubKey(change, i)?.let { mine[it.hex()] = change to i }
                }
            }
            val coins = ArrayList<Coin>(); var total = 0L
            for (i in tx.inputs) {
                val prev = data.txs[i.prevTxidHex] ?: return null
                val praw = runCatching { prev.raw.unhex() }.getOrNull() ?: return null
                val ptx = BitcoinTx.parse(praw) ?: return null
                if (i.vout >= ptx.outputs.size) return null
                val (change, index) = mine[ptx.outputs[i.vout.toInt()].script.hex()] ?: return null
                val v = ptx.outputs[i.vout.toInt()].value
                coins.add(Coin(i.prevTxidHex, i.vout, v, change, index, prev.height, praw))
                total += v
            }
            // A payment of the wallet's that already spends one of these outputs would be thrown out with it.
            for ((id, other) in data.txs) {
                if (id == txid) continue
                val o = runCatching { other.raw.unhex() }.getOrNull()?.let { BitcoinTx.parse(it) }
                if (o != null && o.inputs.any { it.prevTxidHex == txid }) return null
            }
            val out = tx.outputs.sumOf { it.value }
            if (total < out) return null
            var changeAt: Int? = null; var changeIndex: Long? = null
            for ((n, o) in tx.outputs.withIndex()) {
                val m = mine[o.script.hex()]
                if (m != null && m.first) { changeAt = n; changeIndex = m.second }
            }
            return Stuck(txid, tx, coins, changeAt, changeIndex, total - out, tx.vsize)
        }

        /** The replacement for a waiting payment at a higher rate: the same inputs and the same payments, the extra
         *  fee taken from the change. If the change would fall under dust it goes to the fee; if it cannot cover the
         *  fee, confirmed coins from `spare` are added (and change made at `newChangeIndex` if there was none).
         *  BIP-125: the new rate is above the old, and the new fee is at least the old fee plus 1 sat/vB of the new size. */
        fun bump(d: Descriptor, s: Stuck, spare: List<Coin>, feeRate: Double, newChangeIndex: Long?, includePreviousTx: Boolean = true): BumpResult {
            val floor = s.rate.toInt() + 1
            if (feeRate <= s.rate || feeRate < 1) throw SpendProblem.BumpTooLow(max(1, floor))
            val payments = ArrayList<TxOut>()
            for ((n, o) in s.tx.outputs.withIndex()) if (n != s.changeAt) payments.add(o)
            val target = payments.sumOf { it.value }
            val changeIndex = s.changeIndex ?: newChangeIndex
            val changeScript = changeIndex?.let { d.scriptPubKey(true, it) }
            val base = 10.5 + payments.sumOf { outputVsize(it.script) }
            val inV = inputVsize(d); val chV = changeScript?.let { outputVsize(it) } ?: 0.0
            // The size with n inputs, and the least fee BIP-125 and the asked rate allow for it.
            fun need(n: Int, change: Boolean): Pair<Int, Long> {
                val size = ceil(base + n * inV + (if (change) chV else 0.0)).toInt()
                return size to max(ceil(feeRate * size).toLong(), s.fee + size)
            }
            val inputs = ArrayList(s.inputs); var total = inputs.sumOf { it.value }
            val used = inputs.map { it.id }.toSet()
            val more = ArrayDeque(spare.filter { it.height > 0 && it.id !in used }.sortedByDescending { it.value })
            var change = 0L; var size = 0
            while (true) {
                if (changeScript != null) {
                    val w = need(inputs.size, true)
                    if (total >= target + w.second + DUST) { change = total - target - w.second; size = w.first; break }
                }
                val wo = need(inputs.size, false)
                if (total >= target + wo.second) { change = 0; size = wo.first; break }  // what is left over goes to the fee
                if (more.isEmpty()) throw SpendProblem.NotEnough(target + wo.second - total)
                val c = more.removeFirst()
                inputs.add(c); total += c.value
                if (inputs.size > PSBT.LIMIT_INPUTS) throw SpendProblem.TooManyInputs
            }
            // The outputs in their old order, the change in its old place (or last, if it is new).
            val outs = ArrayList<TxOut>(); var changeAt: Int? = null
            for ((n, o) in s.tx.outputs.withIndex()) {
                if (n == s.changeAt) { if (change > 0 && changeScript != null) { changeAt = outs.size; outs.add(TxOut(change, changeScript)) } }
                else outs.add(o)
            }
            if (change > 0 && changeAt == null && changeScript != null) { changeAt = outs.size; outs.add(TxOut(change, changeScript)) }
            if (outs.size > PSBT.LIMIT_OUTPUTS) throw SpendProblem.TooManyOutputs
            val p = assemble(d, inputs, outs, changeAt, changeIndex ?: 0, includePreviousTx)
            val spend = Spend(p, total - target - change, size, inputs, change, if (change > 0) changeIndex else null)
            return BumpResult(spend, s.changeAt != null && change == 0L, inputs.size - s.inputs.size)
        }
    }

    data class BumpResult(val spend: Spend, val droppedChange: Boolean, val added: Int)
}
