// BitcoinSend.kt - building a payment and getting it signed by the KEY by QR:
// the amount (in BTC, sats or the owner's currency), the fee, a review, the
// animated PSBT code for the KEY's camera, scanning its signed answer (every
// signature checked against this wallet), and the broadcast. Twin of the
// SendFlow in favilla-ios App/Bitcoin/BitcoinViews.swift.
package io.favillakey.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.favillakey.protocol.Amount
import io.favillakey.protocol.BitcoinTx
import io.favillakey.protocol.Coin
import io.favillakey.protocol.Descriptor
import io.favillakey.protocol.Exchange
import io.favillakey.protocol.PSBT
import io.favillakey.protocol.Spend
import io.favillakey.protocol.SpendProblem
import io.favillakey.protocol.WalletView
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.roundToLong

/** A request to move chosen coins whole to one of the wallet's own fresh addresses (exposed keys). */
data class MoveReq(val coinIds: Set<String>, val index: Long)

private enum class SendStep { Form, Review, Sign, Ready, Sent }
private enum class AmtUnit { Btc, Sats, Fiat }
private enum class SendScan { None, Address, Signed }

@Composable
fun BtcSend(w: BitcoinWallet, d: Descriptor, v: WalletView, move: MoveReq?, bump: Spend.Stuck? = null, onDone: () -> Unit) {
    val c = Brand.c
    val s = BitcoinStore
    val clip = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val key = "${w.id}|${move?.index}|${bump?.txid}"

    var step by remember(key) { mutableStateOf(SendStep.Form) }
    var address by remember(key) { mutableStateOf(move?.let { d.address(false, it.index) ?: "" } ?: "") }
    var amount by remember(key) { mutableStateOf("") }
    var sendAll by remember(key) { mutableStateOf(move != null) }
    var unit by remember { mutableStateOf(AmtUnit.Btc) }
    var speed by remember(key) { mutableStateOf(if (bump != null) 0 else 1) }
    var customRate by remember { mutableStateOf("") }
    var allowHighFee by remember(key) { mutableStateOf(false) }
    var spend by remember(key) { mutableStateOf<Spend?>(null) }
    var problem by remember(key) { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var txid by remember { mutableStateOf("") }
    var scanning by remember { mutableStateOf(SendScan.None) }

    val coins: List<Coin> = if (move != null) v.coins.filter { move.coinIds.contains(it.id) } else v.coins
    val rate: Double = if (speed == 4) (customRate.replace(",", ".").toDoubleOrNull() ?: 0.0) else s.rates[minOf(speed, s.rates.size - 1)]

    fun typedSats(): Long? {
        val t = amount.trim().replace(",", ".")
        return when (unit) {
            AmtUnit.Btc -> Amount.parseBTC(t)
            AmtUnit.Sats -> t.replace(" ", "").toLongOrNull()?.takeIf { it in 0..2_100_000_000_000_000 }
            AmtUnit.Fiat -> { val p = s.price; val vv = t.toDoubleOrNull(); if (p == null || p <= 0 || vv == null || vv < 0) null else (vv / p * 100_000_000).roundToLong().takeIf { it < 2_100_000_000_000_000 } }
        }
    }

    fun build() {
        problem = null
        if (rate < 1) { problem = "Enter a fee rate of 1 sat/vB or more."; return }
        try {
            val sp: Spend = if (bump != null) {
                val spare = v.coins.filter { it.height > 0 && bump.inputs.none { x -> x.id == it.id } }
                Spend.bump(d, bump, spare, rate, v.nextChange).spend
            } else {
                val sats = if (sendAll) 0L else (typedSats() ?: 0L)
                if (!sendAll && sats == 0L) { problem = if (unit == AmtUnit.Fiat && s.price == null) "No price yet to work the amount out. Type it in BTC or sats." else "Enter the amount."; return }
                Spend.make(d, coins, listOf(Spend.Payment(address.trim(), sats)), rate, v.nextChange, sendAll = sendAll, allowHighFee = allowHighFee)
            }
            sp.fitForQR()
            spend = sp; step = SendStep.Review
        } catch (e: SpendProblem) {
            problem = e.text
            if (e is SpendProblem.FeeTooHigh) { allowHighFee = true; problem = e.text + " Tap REVIEW again to go ahead." }
        }
    }

    fun gotAddress(sc: Scanned) {
        scanning = SendScan.None
        if (sc is Scanned.Text) {
            var str = sc.text.trim()
            if (str.lowercase().startsWith("bitcoin:")) str = str.substring(8)
            val q = str.indexOf('?')
            if (q >= 0) {
                str.substring(q + 1).split("&").forEach { p -> val kv = p.split("=", limit = 2); if (kv.size == 2 && kv[0].lowercase() == "amount" && Amount.parseBTC(kv[1]) != null) { unit = AmtUnit.Btc; amount = kv[1] } }
                str = str.substring(0, q)
            }
            address = if (str.lowercase().startsWith("bc1") || str.lowercase().startsWith("tb1")) str.lowercase() else str
        } else problem = "That code isn't an address."
    }

    fun gotSigned(sc: Scanned) {
        scanning = SendScan.None
        val sp = spend ?: return
        val got = when (sc) {
            is Scanned.Ur -> Exchange.psbt(sc.type, sc.cbor)
            is Scanned.Text -> runCatching { PSBT.parse(java.util.Base64.getDecoder().decode(sc.text.trim())) }.getOrNull()
        }
        if (got == null) { problem = "That code isn't a signed transaction."; return }
        try {
            val n = sp.psbt.merge(got)
            spend = sp
            when {
                sp.psbt.isFullySigned -> { problem = null; step = SendStep.Ready }
                n == 0 -> problem = "No new signature in that code. If this signer has already signed, show the code to the next one."
                else -> problem = null
            }
        } catch (e: PSBT.MergeProblem) {
            problem = if (e is PSBT.MergeProblem.DifferentTransaction)
                "The KEY answered for a different transaction. Nothing was taken. Start the signing again from this code."
            else "A signature in that code doesn't check out for this wallet. Nothing was taken. Is this the right KEY, and has it registered this wallet?"
        }
    }

    if (scanning != SendScan.None) {
        BtcScanner(
            prompt = if (scanning == SendScan.Address) "Scan the address to pay." else "Scan the signed transaction on the KEY's screen.",
            onCancel = { scanning = SendScan.None },
            onResult = { if (scanning == SendScan.Address) gotAddress(it) else gotSigned(it) },
        )
        return
    }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        problem?.let { Text(it, style = Brand.small, color = c.danger) }
        when (step) {
            SendStep.Form -> {
                if (bump != null) Card {
                    SectionLabel("Bump the fee")
                    Spacer(Modifier.height(6.dp))
                    Text("This replaces an unconfirmed payment of yours with the same recipients and a higher fee. Bumping replaces the transaction, so it gets a new id.", style = Brand.small, color = c.grey)
                    Spacer(Modifier.height(8.dp))
                    KV("Now paying", "${bump.rate.toInt()} sat/vB")
                }
                if (move != null) Card { Text(if (coins.size == 1) "Moving 1 exposed coin to a fresh address" else "Moving ${coins.size} exposed coins to a fresh address", style = Brand.font(15, FontWeight.SemiBold), color = c.ink); Spacer(Modifier.height(4.dp)); Text("Everything in the chosen coins goes to this wallet's next unused address, less the fee.", style = Brand.small, color = c.grey) }
                if (move == null && bump == null) {
                    Field("Pay to", address, { address = it }, hint = "bc1q...")
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        LinkButton("Scan") { problem = null; scanning = SendScan.Address }
                        LinkButton("Paste") { clip.getText()?.let { gotAddress(Scanned.Text(it.text)) } }
                    }
                    AmountPanel(unit, { unit = it }, amount, { amount = it }, sendAll, { sendAll = it }, typedSats(), coins.sumOf { it.value })
                }
                FeePanel(speed, { speed = it }, customRate, { customRate = it }, s.rates, w.data.syncedAt == 0)
                BrandButton("REVIEW", enabled = (bump != null || (address.trim().isNotEmpty() && (sendAll || amount.isNotEmpty())))) { build() }
            }
            SendStep.Review -> spend?.let { sp ->
                ReviewPage(sp, address, d)
                BrandButton("SIGN ON THE KEY") { step = SendStep.Sign }
                BrandButton("CHANGE IT", filled = false) { step = SendStep.Form }
            }
            SendStep.Sign -> spend?.let { sp ->
                val have = sp.psbt.signatureCount(0)
                SectionLabel(if (d.isMultisig) "Signature ${minOf(have.first + 1, have.second)} of ${have.second}" else "For the KEY's camera")
                AnimatedQr { n -> Exchange.psbtEncoder(sp.psbt, n) }
                Text("Hold the KEY's camera to this code until it has read every frame. Then check the address and amount on the KEY's own screen: that screen, not this one, is what you are signing.", style = Brand.small, color = c.grey)
                BrandButton("SCAN THE KEY'S ANSWER") { problem = null; scanning = SendScan.Signed }
                BrandButton("BACK", filled = false) { step = SendStep.Review }
            }
            SendStep.Ready -> {
                val sp = spend; val tx = sp?.psbt?.finalized()
                if (sp != null && tx != null) {
                    val paid = tx.outputs.sumOf { it.value } - sp.changeValue
                    Card {
                        SectionLabel("Signed. Ready to send")
                        Spacer(Modifier.height(6.dp))
                        Text("Every signature has been checked against this wallet's keys. Sending cannot be undone.", style = Brand.small, color = c.grey)
                        Spacer(Modifier.height(8.dp))
                        KV("To", if (address.isBlank()) "Same recipients (replacement)" else address.take(12) + "…" + address.takeLast(8))
                        KV("Amount", "${Amount.btc(paid)} BTC", strong = true)
                        KV("Fee", "${Amount.sats(sp.fee)} sats")
                    }
                    BrandButton(if (busy) "SENDING" else "SEND IT", enabled = !busy) {
                        busy = true; problem = null
                        scope.launch {
                            try { txid = s.broadcast(tx); step = SendStep.Sent } catch (e: Exception) { problem = "The server didn't take it: " + ((e as? io.favillakey.protocol.ElectrumFailure)?.text ?: e.message ?: "failed") }
                            busy = false
                        }
                    }
                    BrandButton("NOT NOW", filled = false) { step = SendStep.Form; spend = null }
                }
            }
            SendStep.Sent -> {
                Card {
                    SectionLabel("Sent")
                    Spacer(Modifier.height(6.dp))
                    Text("The payment is on its way.", style = Brand.font(16, FontWeight.SemiBold), color = c.ink)
                    Spacer(Modifier.height(6.dp))
                    Text(txid, style = Brand.font(12).copy(fontFamily = FontFamily.Monospace), color = c.grey)
                    Spacer(Modifier.height(8.dp))
                    LinkButton("Copy the transaction id") { clip.setText(AnnotatedString(txid)) }
                }
                BrandButton("DONE") { onDone() }
            }
        }
    }
}

@Composable
private fun ReviewPage(sp: Spend, address: String, d: Descriptor) {
    val c = Brand.c
    val paid = sp.psbt.tx.outputs.sumOf { it.value } - sp.changeValue
    Card {
        SectionLabel("Check the payment")
        Spacer(Modifier.height(6.dp))
        if (address.isBlank()) Text("Replacement — the same recipients, a higher fee", style = Brand.font(15, FontWeight.SemiBold), color = c.ink)
        else Text(groupFours(address), style = Brand.font(15, FontWeight.SemiBold).copy(fontFamily = FontFamily.Monospace), color = c.ink)
        Spacer(Modifier.height(8.dp)); Hairline(); Spacer(Modifier.height(8.dp))
        KV("Amount", "${Amount.btc(paid)} BTC", strong = true)
        BitcoinStore.fiat(paid)?.let { KV("", "${Amount.sats(paid)} sats · about $it") } ?: KV("", "${Amount.sats(paid)} sats")
        KV("Fee", "${Amount.sats(sp.fee)} sats · ${"%.1f".format(sp.fee.toDouble() / max(1, sp.vsize))} sat/vB")
        KV("Total leaving", "${Amount.btc(paid + sp.fee)} BTC")
        if (sp.changeValue > 0) KV("Change back", "${Amount.btc(sp.changeValue)} BTC")
        KV("Coins spent", "${sp.inputs.size}")
    }
    if (sp.psbt.inputs.any { it.previousTx == null }) Card { Text("This payment is too large to carry its previous transactions in the QR, so the KEY shows the amounts as stated, not proven. Check them on its screen.", style = Brand.small, color = c.brass) }
    Card {
        SectionLabel("On the KEY")
        Spacer(Modifier.height(6.dp))
        Text(if (d.isMultisig) "Each signer in turn: power the KEY on, choose BITCOIN, enter the BTC PIN, choose SIGN. ${d.threshold} of ${d.keys.size} must sign." else "Power the KEY on, choose BITCOIN, enter the BTC PIN, choose SIGN. Its camera reads the code on the next page.", style = Brand.small, color = c.grey)
    }
}

@Composable
private fun AmountPanel(unit: AmtUnit, setUnit: (AmtUnit) -> Unit, amount: String, setAmount: (String) -> Unit, sendAll: Boolean, setSendAll: (Boolean) -> Unit, sats: Long?, spendable: Long) {
    val c = Brand.c
    Card {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel("Amount"); Spacer(Modifier.weight(1f))
            Segment(unit, setUnit)
        }
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Box(Modifier.weight(1f)) {
                if (amount.isEmpty() && !sendAll) Text(if (unit == AmtUnit.Btc) "0.00000000" else "0", style = Brand.font(22, FontWeight.Bold), color = c.faint)
                BasicTextField(
                    value = if (sendAll) "" else amount, onValueChange = setAmount, singleLine = true, enabled = !sendAll,
                    textStyle = Brand.font(22, FontWeight.Bold).copy(color = c.ink), cursorBrush = SolidColor(c.brass),
                    keyboardOptions = KeyboardOptions(keyboardType = if (unit == AmtUnit.Sats) KeyboardType.Number else KeyboardType.Decimal),
                )
            }
            Text(if (unit == AmtUnit.Btc) "BTC" else if (unit == AmtUnit.Sats) "SATS" else BitcoinStore.currency.ifEmpty { "$" }, style = Brand.font(13, FontWeight.SemiBold), color = c.brass)
        }
        if (!sendAll && sats != null && sats > 0) {
            val parts = listOfNotNull(if (unit != AmtUnit.Btc) "${Amount.btc(sats)} BTC" else null, if (unit != AmtUnit.Sats) "${Amount.sats(sats)} sats" else null, if (unit != AmtUnit.Fiat) BitcoinStore.fiat(sats) else null)
            Text(parts.joinToString("  ·  "), style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 6.dp))
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(22.dp).clip(RoundedCornerShape(6.dp)).background(if (sendAll) c.brassFill else c.card).border(1.dp, c.line, RoundedCornerShape(6.dp)).clickable { setSendAll(!sendAll) }, contentAlignment = Alignment.Center) { if (sendAll) Icon(Glyph.Check, c.onBrass, 16.dp) }
            Spacer(Modifier.width(10.dp))
            Text("Send everything", style = Brand.body, color = c.ink, modifier = Modifier.clickable { setSendAll(!sendAll) })
        }
        Text("Spendable: ${Amount.btc(spendable)} BTC", style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 6.dp))
    }
}

@Composable
private fun Segment(unit: AmtUnit, setUnit: (AmtUnit) -> Unit) {
    val c = Brand.c
    Row(Modifier.clip(RoundedCornerShape(10.dp)).background(c.bg).border(1.dp, c.line, RoundedCornerShape(10.dp))) {
        for (u in AmtUnit.values()) {
            val on = u == unit
            val label = when (u) { AmtUnit.Btc -> "BTC"; AmtUnit.Sats -> "sats"; AmtUnit.Fiat -> BitcoinStore.currency.ifEmpty { "$" } }
            Box(Modifier.clip(RoundedCornerShape(8.dp)).background(if (on) c.brassFill else androidx.compose.ui.graphics.Color.Transparent).clickable { setUnit(u) }.padding(horizontal = 12.dp, vertical = 7.dp), contentAlignment = Alignment.Center) {
                Text(label, style = Brand.font(13, FontWeight.SemiBold), color = if (on) c.onBrass else c.grey)
            }
        }
    }
}

@Composable
private fun FeePanel(speed: Int, setSpeed: (Int) -> Unit, customRate: String, setCustom: (String) -> Unit, rates: List<Double>, placeholder: Boolean) {
    val c = Brand.c
    val names = listOf("Next block", "Within the hour", "Today", "No hurry")
    Card {
        SectionLabel("Fee")
        Spacer(Modifier.height(4.dp))
        names.forEachIndexed { i, name ->
            Row(Modifier.fillMaxWidth().clickable { setSpeed(i) }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Radio(speed == i); Spacer(Modifier.width(10.dp))
                Text(name, style = Brand.body, color = c.ink, modifier = Modifier.weight(1f))
                Text("${rates.getOrElse(minOf(i, rates.size - 1)) { 1.0 }.toInt()} sat/vB", style = Brand.small, color = c.grey)
            }
        }
        Row(Modifier.fillMaxWidth().clickable { setSpeed(4) }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Radio(speed == 4); Spacer(Modifier.width(10.dp))
            Text("My own rate", style = Brand.body, color = c.ink, modifier = Modifier.weight(1f))
            if (speed == 4) Box(Modifier.width(90.dp)) {
                if (customRate.isEmpty()) Text("sat/vB", style = Brand.body, color = c.faint)
                BasicTextField(customRate, setCustom, singleLine = true, textStyle = Brand.body.copy(color = c.ink), cursorBrush = SolidColor(c.brass), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
            }
        }
        if (placeholder) Text("These are placeholders until the wallet has been read from a server.", style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 4.dp))
    }
}

@Composable
private fun Radio(on: Boolean) {
    val c = Brand.c
    Box(Modifier.size(20.dp).clip(RoundedCornerShape(50)).border(2.dp, if (on) c.brass else c.grey, RoundedCornerShape(50)), contentAlignment = Alignment.Center) {
        if (on) Box(Modifier.size(10.dp).clip(RoundedCornerShape(50)).background(c.brass))
    }
}

@Composable
private fun KV(k: String, v: String, strong: Boolean = false) {
    val c = Brand.c
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.Top) {
        Text(k, style = Brand.small, color = c.grey, modifier = Modifier.weight(1f))
        Text(v, style = Brand.font(if (strong) 17 else 15, FontWeight.SemiBold), color = c.ink)
    }
}

@Composable
private fun LinkButton(label: String, onClick: () -> Unit) {
    Text(label, style = Brand.font(15, FontWeight.SemiBold), color = Brand.c.brass, modifier = Modifier.clickable(onClick = onClick))
}

private fun groupFours(a: String): String = a.chunked(4).joinToString(" ")
