// BitcoinVault.kt - opening a quantum vault on this phone: one coin in, one
// output out. The phone searches for a version of the payment the vault's
// secrets line up with (VaultSpend, the tested engine in :protocol), shows the
// KEY the request with the deposit transaction as a moving code (FVPS v2),
// scans the KEY's openings (FVPW), checks them, and broadcasts at once.
//
// This is the LOCAL search only. The search on the owner's computer (remote,
// by QR or over the Nostr link) is not built on Android yet. The on-phone
// search is only practical for the sample vault and low levels; a real level
// 80 or 88 vault is close to a day of computing here, so the remote path is
// the one meant for real use. Twin of the LOCAL half of VaultViews.swift.
package io.favillakey.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.favillakey.protocol.Amount
import io.favillakey.protocol.BitcoinNetwork
import io.favillakey.protocol.BitcoinTx
import io.favillakey.protocol.Coin
import io.favillakey.protocol.Script
import io.favillakey.protocol.TxOut
import io.favillakey.protocol.URCBOR
import io.favillakey.protocol.UREncoder
import io.favillakey.protocol.VaultLock
import io.favillakey.protocol.VaultSpend
import io.favillakey.protocol.WalletView
import io.favillakey.protocol.hex
import io.favillakey.protocol.unhex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

private enum class VStep { Scan, Signed }

@Composable
fun VaultOpenFlow(w: BitcoinWallet, lock: VaultLock, v: WalletView?, onDone: () -> Unit) {
    val c = Brand.c
    val s = BitcoinStore
    val clip = LocalClipboardManager.current
    val scope = rememberCoroutineScope()

    var address by remember(w.id) { mutableStateOf("") }
    var rate by remember(w.id) { mutableStateOf(1) }
    var problem by remember(w.id) { mutableStateOf<String?>(null) }
    var searching by remember(w.id) { mutableStateOf(false) }
    var searched by remember(w.id) { mutableStateOf(0L) }
    var sentId by remember(w.id) { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var scanningAnswer by remember(w.id) { mutableStateOf(false) }
    var remoteSpend by remember(w.id) { mutableStateOf<VaultSpend?>(null) }
    var remoteDeposit by remember(w.id) { mutableStateOf<ByteArray?>(null) }
    var scanningFsr by remember(w.id) { mutableStateOf(false) }
    val stopFlag = remember(w.id) { AtomicBoolean(false) }

    val coin: Coin? = v?.coins?.maxByOrNull { it.value }

    fun depositOf(txid: String): ByteArray? = w.data.txs[txid.lowercase()]?.raw?.let { runCatching { it.unhex() }.getOrNull() }

    // Validate the form and build the spend + deposit (checked as the KEY will), or set `problem` and return null.
    fun prepare(cn: Coin): Pair<VaultSpend, ByteArray>? {
        val pay = Script.scriptPubKey(address.trim(), BitcoinNetwork.MAINNET)
        val deposit = depositOf(cn.txid)
        if (pay == null) { problem = "That isn't a Bitcoin address."; return null }
        if (deposit == null) { problem = "This phone does not hold the deposit transaction yet. Re-read from a server (the round arrow on the wallet page), then try again."; return null }
        val perVb = maxOf(1.0, s.rates.getOrElse(minOf(rate, s.rates.size - 1)) { 1.0 })
        val prev = runCatching { cn.txid.unhex().reversedArray() }.getOrNull() ?: run { problem = "The coin id could not be read."; return null }
        val fee = (perVb * VaultSpend.vsize(lock, listOf(TxOut(0L, pay)))).toLong()
        if (cn.value <= fee + 546) { problem = "The coin is too small to cover the fee."; return null }
        val sp2 = VaultSpend.make(lock, prev, cn.vout, cn.value, listOf(TxOut(cn.value - fee, pay)))
            ?: run { problem = "This vault cannot be opened with the engine as it stands."; return null }
        val dummy = List(lock.h) { VaultSpend.Pick(0, 1) }
        try { sp2.request(dummy, deposit) } catch (e: VaultSpend.Problem) {
            problem = "The deposit does not fit (" + e.javaClass.simpleName + "). Re-read from a server, then try again. Nothing was searched."
            return null
        }
        return sp2 to deposit
    }

    // Scanning the KEY's answer.
    if (scanningAnswer) {
        BtcScanner(
            prompt = "Scan the openings on the KEY's screen.",
            onCancel = { scanningAnswer = false },
            onResult = { sc ->
                scanningAnswer = false
                val req = w.vaultRequest
                val kept = if (req != null) runCatching { VaultSpend.read(lock, req) }.getOrNull() else null
                val answer = (sc as? Scanned.Ur)?.takeIf { it.type == "bytes" }?.let { URCBOR.decode(it.cbor)?.data }
                    ?: (sc as? Scanned.Text)?.let { runCatching { it.text.trim().unhex() }.getOrNull() }
                when {
                    kept == null -> problem = "The kept request could not be read. Start again."
                    answer == null -> problem = "That code is not the KEY's openings."
                    else -> try {
                        val tx = kept.first.checked(answer, kept.second)   // throws VaultSpend.Problem on any bad opening
                        s.keepVaultTx(w, tx)                               // keep before broadcast: the openings are what a forger needs
                        problem = null
                        busy = true
                        scope.launch {
                            try { sentId = s.broadcast(BitcoinTx.parse(tx) ?: error("bad tx")) }
                            catch (e: Exception) { problem = "NOT SENT. The openings are good and kept, but the server did not take the payment: " + ((e as? io.favillakey.protocol.ElectrumFailure)?.text ?: e.message ?: "failed") + " Tap SEND AGAIN." }
                            busy = false
                        }
                    } catch (e: VaultSpend.Problem) {
                        problem = "Those openings do not check out (" + e.javaClass.simpleName + "). Nothing was taken or sent."
                    }
                }
            },
        )
        return
    }

    // Scanning the computer's search answer (FSR, remote search by QR).
    if (scanningFsr) {
        BtcScanner(
            prompt = "Scan the answer the computer shows (FVSR).",
            onCancel = { scanningFsr = false },
            onResult = { sc ->
                scanningFsr = false
                val sp = remoteSpend; val dep = remoteDeposit
                val fsr = (sc as? Scanned.Ur)?.takeIf { it.type == "bytes" }?.let { URCBOR.decode(it.cbor)?.data }
                    ?: (sc as? Scanned.Text)?.let { runCatching { it.text.trim().unhex() }.getOrNull() }
                when {
                    sp == null || dep == null -> problem = "The job was cleared. Start the remote search again."
                    fsr == null -> problem = "That code is not the computer's answer."
                    else -> try {
                        val taken = sp.taking(fsr)                 // re-solves on the phone; throws on a bad answer
                        val req = taken.first.request(taken.second, dep)
                        remoteSpend = null; remoteDeposit = null; problem = null
                        s.keepVaultRequest(w, req)
                    } catch (e: VaultSpend.Problem) {
                        problem = "That answer does not open this vault (" + e.javaClass.simpleName + "). Nothing was kept."
                    }
                }
            },
        )
        return
    }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        SectionLabel("Open the vault")
        problem?.let { Text(it, style = Brand.small, color = c.danger) }

        val sent = sentId
        val keptTx = w.vaultTx
        val keptReq = w.vaultRequest
        when {
            sent != null -> {
                Card {
                    Text("Sent", style = Brand.font(16, FontWeight.SemiBold), color = c.good)
                    Spacer(Modifier.height(6.dp))
                    Text("The vault is open and the payment is on its way.", style = Brand.small, color = c.grey)
                    Spacer(Modifier.height(6.dp))
                    Text(sent, style = Brand.font(12).copy(fontFamily = FontFamily.Monospace), color = c.grey)
                    Spacer(Modifier.height(8.dp))
                    LinkTextV("Copy the transaction id") { clip.setText(AnnotatedString(sent)) }
                }
                BrandButton("DONE") { onDone() }
            }
            keptTx != null -> {
                // Signed, but not confirmed sent (or the broadcast failed): offer to send again.
                Card {
                    SectionLabel("Signed")
                    Spacer(Modifier.height(6.dp))
                    Text("The KEY has opened the vault and the payment is built. If it has not reached the network, send it again.", style = Brand.small, color = c.grey)
                }
                BrandButton(if (busy) "SENDING" else "SEND AGAIN", enabled = !busy) {
                    busy = true; problem = null
                    scope.launch {
                        try { sentId = s.broadcast(BitcoinTx.parse(keptTx) ?: error("bad tx")) }
                        catch (e: Exception) { problem = "NOT SENT: " + ((e as? io.favillakey.protocol.ElectrumFailure)?.text ?: e.message ?: "failed") }
                        busy = false
                    }
                }
            }
            keptReq != null -> {
                SectionLabel("Show the KEY")
                Text("Hold the KEY's camera to this code until it has read every frame, then on the KEY check the payment and press to open the vault. This is the one request for this vault; the KEY will not open it twice.", style = Brand.small, color = c.grey)
                AnimatedQr(plainOnly = true) { n -> UREncoder("bytes", URCBOR.Bytes(keptReq).encoded(), n) }
                BrandButton("SCAN THE KEY'S OPENINGS") { problem = null; scanningAnswer = true }
                BrandButton("START OVER", filled = false) { s.keepVaultRequestClear(w) }
            }
            remoteSpend != null -> {
                SectionLabel("Hand the search to your computer")
                Text("On your computer: the Favilla vault page, Search for a phone. Show it this code (FVSJ: the public lock and this payment, no secrets). When it finds the spend, scan the answer it shows back.", style = Brand.small, color = c.grey)
                AnimatedQr(plainOnly = true) { n -> UREncoder("bytes", URCBOR.Bytes(remoteSpend!!.job()).encoded(), n) }
                BrandButton("SCAN THE COMPUTER'S ANSWER") { problem = null; scanningFsr = true }
                BrandButton("CANCEL", filled = false) { remoteSpend = null; remoteDeposit = null }
            }
            searching -> {
                Card {
                    SectionLabel("Searching on this phone")
                    Spacer(Modifier.height(8.dp))
                    Text("Searched ${searched} sequences so far.", style = Brand.font(15, FontWeight.SemiBold), color = c.ink)
                    Spacer(Modifier.height(6.dp))
                    Text("Looking for a version of the payment the vault's secrets line up with. For a real level ${lock.level} vault this can take close to a day on a phone; the sample finds it at once.", style = Brand.small, color = c.grey)
                }
                BrandButton("STOP", filled = false) { stopFlag.set(true) }
            }
            coin == null -> Card {
                Text(if (v?.rows?.isEmpty() != false) "Nothing to spend yet" else "This vault has been opened", style = Brand.font(15, FontWeight.SemiBold), color = c.ink)
                Spacer(Modifier.height(6.dp))
                Text(if (v?.rows?.isEmpty() != false) "Pay into the vault first (Receive). It takes one deposit." else "Its coin has been spent. A vault opens once.", style = Brand.small, color = c.grey)
            }
            else -> {
                if ((v?.coins?.size ?: 0) > 1) Card {
                    Text("This vault holds ${v?.coins?.size} coins", style = Brand.font(15, FontWeight.SemiBold), color = c.danger)
                    Spacer(Modifier.height(4.dp))
                    Text("The KEY opens a vault once, and that spends one coin. This spends the largest, ${Amount.btc(coin.value)}. The others can never be spent through the KEY.", style = Brand.small, color = c.grey)
                }
                Card {
                    SectionLabel("From the vault")
                    Spacer(Modifier.height(4.dp))
                    Text("${Amount.btc(coin.value)} BTC", style = Brand.font(20, FontWeight.Bold), color = c.ink)
                    if (coin.height == 0) Text("Not in a block yet. Wait for it to confirm before opening.", style = Brand.small, color = c.brass, modifier = Modifier.padding(top = 4.dp))
                }
                Card {
                    SectionLabel("Pay the whole coin to")
                    Spacer(Modifier.height(6.dp))
                    Box {
                        if (address.isEmpty()) Text("bc1q...", style = Brand.body, color = c.faint)
                        BasicTextField(address, { address = it.trim() }, singleLine = true, textStyle = Brand.body.copy(color = c.ink), cursorBrush = SolidColor(c.brass), modifier = Modifier.fillMaxWidth())
                    }
                    Spacer(Modifier.height(8.dp))
                    LinkTextV("Paste") { clip.getText()?.let { address = it.text.trim().removePrefix("bitcoin:").substringBefore("?") } }
                }
                VaultFeeRow(rate) { rate = it }
                Text("The fee is final: the KEY's openings commit to the whole payment, so it cannot be raised later.", style = Brand.small, color = c.grey)
                SectionLabel("Find the spend")
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    Box(Modifier.weight(1f)) {
                        BrandButton("ON THIS PHONE", enabled = address.isNotBlank() && coin.height != 0) {
                            problem = null
                            val got = prepare(coin) ?: return@BrandButton
                            val sp2 = got.first; val deposit = got.second
                            searching = true; searched = 0; stopFlag.set(false)
                            scope.launch {
                                val found = withContext(Dispatchers.Default) {
                                    var sq = 0L; var r: Pair<List<VaultSpend.Pick>, Int>? = null
                                    while (!stopFlag.get()) {
                                        r = sp2.search(sq) { stopFlag.get() }
                                        if (r != null) break
                                        sq++; searched = sq
                                    }
                                    r
                                }
                                searching = false
                                if (found != null && !stopFlag.get()) {
                                    val req = runCatching { sp2.request(found.first, deposit) }.getOrNull()
                                    if (req != null) s.keepVaultRequest(w, req) else problem = "The spend was found but the request could not be built."
                                } else if (stopFlag.get()) problem = "Search stopped."
                            }
                        }
                    }
                    Box(Modifier.weight(1f)) {
                        BrandButton("ON MY COMPUTER", filled = false, enabled = address.isNotBlank() && coin.height != 0) {
                            problem = null
                            val got = prepare(coin) ?: return@BrandButton
                            remoteSpend = got.first; remoteDeposit = got.second
                        }
                    }
                }
                Text("On this phone is practical for the sample and low levels; a real level ${lock.level} vault is close to a day here, so hand the search to your computer. The remote search over the Nostr link is not built on Android yet, only the QR way.", style = Brand.small, color = c.brass)
            }
        }
    }
}

@Composable
private fun VaultFeeRow(rate: Int, onPick: (Int) -> Unit) {
    val c = Brand.c
    val names = listOf("Next block", "Hour", "Today", "No hurry")
    Card {
        SectionLabel("Fee")
        Spacer(Modifier.height(4.dp))
        names.forEachIndexed { i, name ->
            Row(Modifier.fillMaxWidth().clickable { onPick(i) }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(18.dp).clip(RoundedCornerShape(50)).border(2.dp, if (rate == i) c.brass else c.grey, RoundedCornerShape(50)), contentAlignment = Alignment.Center) {
                    if (rate == i) Box(Modifier.size(9.dp).clip(RoundedCornerShape(50)).background(c.brass))
                }
                Spacer(Modifier.width(10.dp))
                Text(name, style = Brand.body, color = c.ink, modifier = Modifier.weight(1f))
                Text("${BitcoinStore.rates.getOrElse(minOf(i, BitcoinStore.rates.size - 1)) { 1.0 }.toInt()} sat/vB", style = Brand.small, color = c.grey)
            }
        }
    }
}

@Composable
private fun LinkTextV(label: String, onClick: () -> Unit) {
    Text(label, style = Brand.font(15, FontWeight.SemiBold), color = Brand.c.brass, modifier = Modifier.clickable(onClick = onClick))
}
