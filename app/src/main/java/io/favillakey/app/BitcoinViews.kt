// BitcoinViews.kt - BITCOIN mode's screens: the home page of wallets, and a
// wallet's own page (balance, address, history). Watch-only; the KEY signs by
// QR. Twin of favilla-ios App/Bitcoin/BitcoinViews.swift (first slice: home +
// wallet page; receive/send/coins/add and the vault pages follow).
package io.favillakey.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.shape.CircleShape
import io.favillakey.protocol.AddressSet
import io.favillakey.protocol.Amount
import io.favillakey.protocol.Descriptor
import io.favillakey.protocol.Exchange
import io.favillakey.protocol.Spend
import io.favillakey.protocol.URCBOR
import io.favillakey.protocol.VaultLock
import io.favillakey.protocol.WalletView
import io.favillakey.protocol.hex
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The four wallet kinds, as a short name and a line drawing (the iPhone app's BtcKey/BtcKeyShield/BtcKeyRing/BtcVault). */
private enum class Kind { Xpub, Private, Multisig, Vault }

private fun kindOf(d: Descriptor?): Kind = when {
    d == null -> Kind.Xpub
    d.isVault -> Kind.Vault
    d.isAddressOnly -> Kind.Private
    d.isMultisig -> Kind.Multisig
    else -> Kind.Xpub
}

private fun kindName(d: Descriptor?): String = when (kindOf(d)) {
    Kind.Vault -> "Quantum vault" + (if (d?.vault?.tagged == true) " V2" else "") + (d?.vault?.let { " · level ${it.level}" } ?: "")
    Kind.Private -> "Single sig (private)"
    Kind.Multisig -> "Multisig ${d?.threshold}-of-${d?.keys?.size}"
    Kind.Xpub -> "Single sig (xpub)"
}

@Composable
private fun KindIcon(kind: Kind, tint: Color, size: Dp = 26.dp) {
    Canvas(Modifier.size(size)) {
        val u = this.size.width / 24f
        val w = 1.9f * u
        fun line(x1: Float, y1: Float, x2: Float, y2: Float) =
            drawLine(tint, Offset(x1 * u, y1 * u), Offset(x2 * u, y2 * u), strokeWidth = w, cap = StrokeCap.Round)
        fun ring(cx: Float, cy: Float, r: Float) = drawCircle(tint, r * u, Offset(cx * u, cy * u), style = Stroke(w))
        fun key(ox: Float, oy: Float, s: Float) {
            ring(ox + 5f * s, oy + 12f * s, 3.2f * s)
            line(ox + 8.2f * s, oy + 12f * s, ox + 17f * s, oy + 12f * s)
            line(ox + 14f * s, oy + 12f * s, ox + 14f * s, oy + 15f * s); line(ox + 17f * s, oy + 12f * s, ox + 17f * s, oy + 14.5f * s)
        }
        fun shield() {
            val p = androidx.compose.ui.graphics.Path().apply {
                moveTo(12 * u, 2.5f * u); lineTo(20 * u, 5.5f * u); lineTo(20 * u, 12 * u)
                cubicTo(20 * u, 17.5f * u, 16.5f * u, 20.5f * u, 12 * u, 22 * u)
                cubicTo(7.5f * u, 20.5f * u, 4 * u, 17.5f * u, 4 * u, 12 * u); lineTo(4 * u, 5.5f * u); close()
            }
            drawPath(p, tint, style = Stroke(w))
        }
        when (kind) {
            Kind.Xpub -> key(0f, 0f, 1f)
            Kind.Private -> { shield(); key(0.5f, 0f, 0.7f) }
            Kind.Multisig -> { ring(8f, 9f, 3f); ring(14f, 11f, 3f); ring(11f, 15f, 3f) }
            Kind.Vault -> {
                shield()
                // an atom: a nucleus and three orbits around the centre
                drawCircle(tint, 1.6f * u, Offset(12 * u, 12.5f * u))
                for (a in listOf(0f, 60f, 120f)) {
                    rotate(a, Offset(12 * u, 12.5f * u)) {
                        drawArc(tint, 0f, 360f, false, topLeft = Offset(6.5f * u, 10.7f * u), size = Size(11f * u, 3.6f * u), style = Stroke(w * 0.75f))
                    }
                }
            }
        }
    }
}

@Composable
private fun BackButton(label: String, onClick: () -> Unit) {
    RoundButton(label = label, onClick = onClick) { Icon(Glyph.Chevron, Brand.c.brass, 18.dp, Modifier.rotate(180f)) }
}

@Composable
fun BitcoinScreen(m: AppModel) {
    val s = BitcoinStore
    val ctx = LocalContext.current
    androidx.compose.runtime.LaunchedEffect(Unit) { s.ensureLoaded(ctx) }
    when {
        s.open != null -> BtcWalletPage(s.open!!)
        s.adding -> BtcAddWallet()
        else -> BtcHome(m)
    }
}

@Composable
private fun BtcHome(m: AppModel) {
    val c = Brand.c
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        TopBar(
            left = { BackButton("Back to modes") { m.go(Screen.Home) } },
            right = { CurrencyChip() },
        )
        Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Column(Modifier.padding(top = 10.dp, bottom = 4.dp)) {
                Text("Bitcoin", style = Brand.headline, color = c.ink)
                Text("Watch-only wallets. The KEY signs by QR, with its radios off.", style = Brand.body, color = c.grey, modifier = Modifier.padding(top = 6.dp))
            }
            SectionLabel("Your wallets")
            if (BitcoinStore.wallets.isEmpty()) {
                Card { Text("No wallets yet. Add one from the KEY to watch its balance and build payments for it to sign.", style = Brand.body, color = c.grey) }
            } else {
                for (w in BitcoinStore.wallets) WalletRow(w) { BitcoinStore.open = w }
            }
            Card(padding = 0.dp) {
                Row(
                    Modifier.fillMaxWidth().clickable { BitcoinStore.adding = true }.padding(horizontal = 16.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(Glyph.Plus, c.brass, 20.dp)
                    Text("Add a wallet", style = Brand.font(16, FontWeight.SemiBold), color = c.ink)
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun WalletRow(w: BitcoinWallet, onClick: () -> Unit) {
    val c = Brand.c
    val d = w.parsed
    val balance = BitcoinStore.view(w)?.balance ?: 0L
    Card(padding = 0.dp) {
        Row(
            Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(c.bg).border(1.dp, c.line, RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
                KindIcon(kindOf(d), c.brass)
            }
            Column(Modifier.weight(1f)) {
                Text(w.name, style = Brand.font(16, FontWeight.SemiBold), color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(kindName(d), style = Brand.small, color = c.grey, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text("${Amount.btc(balance)} BTC", style = Brand.font(15, FontWeight.SemiBold), color = c.ink)
                BitcoinStore.fiat(balance)?.let { Text(it, style = Brand.small, color = c.grey) }
            }
        }
    }
}

@Composable
private fun CurrencyChip() {
    val c = Brand.c
    val ctx = LocalContext.current
    val label = BitcoinStore.currency.ifEmpty { "No currency" }
    // Tapping cycles None -> the listed currencies and back, kept for next time.
    Box(
        Modifier.clip(RoundedCornerShape(50)).background(c.card).border(1.dp, c.line, RoundedCornerShape(50))
            .clickable {
                val order = listOf("") + BitcoinStore.currencies
                val next = order[(order.indexOf(BitcoinStore.currency).coerceAtLeast(0) + 1) % order.size]
                BitcoinStore.setCurrency(next, ctx)
            }
            .padding(horizontal = 14.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) { Text(label, style = Brand.font(13, FontWeight.SemiBold), color = c.grey, maxLines = 1) }
}

// ---- A wallet's page

@Composable
private fun BtcWalletPage(w: BitcoinWallet) {
    val c = Brand.c
    val ctx = LocalContext.current
    val clip = LocalClipboardManager.current
    val d = w.parsed
    val v = BitcoinStore.view(w)
    var tab by remember(w.id) { mutableStateOf(0) }
    var move by remember(w.id) { mutableStateOf<MoveReq?>(null) }
    var bump by remember(w.id) { mutableStateOf<Spend.Stuck?>(null) }
    var showInfo by remember(w.id) { mutableStateOf(false) }
    var showLow by remember(w.id) { mutableStateOf(false) }
    var showExposed by remember(w.id) { mutableStateOf(false) }
    // Read the wallet from a server the first time it is opened (unless it is a demo wallet); get the price for fiat.
    androidx.compose.runtime.LaunchedEffect(w.id) { if (w.data.txs.isEmpty()) BitcoinStore.syncOpen(ctx); BitcoinStore.refreshPrice() }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        TopBar(
            left = { BackButton("Back to wallets") { BitcoinStore.clearSyncStatus(); BitcoinStore.open = null } },
            right = { RoundButton(label = "Wallet details", onClick = { showInfo = !showInfo }) { Icon(Glyph.Info, c.brass, 20.dp) } },
        )
        Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    KindIcon(kindOf(d), c.brass, 22.dp)
                    Text(w.name, style = Brand.font(18, FontWeight.Bold), color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Text(kindName(d) + "  ·  KEY ${d?.fingerprint?.hex() ?: ""}", style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 2.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(14.dp))
                Text("${Amount.btc(v?.balance ?: 0L)} BTC", style = Brand.font(34, FontWeight.Bold), color = c.ink)
                val fiat = BitcoinStore.fiat(v?.balance ?: 0L)
                Text("${Amount.sats(v?.balance ?: 0L)} sats" + (fiat?.let { "  ·  $it" } ?: ""), style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 2.dp))
                if ((v?.unconfirmed ?: 0L) != 0L) {
                    val u = v!!.unconfirmed
                    Text("${if (u > 0) "+" else "−"}${Amount.sats(kotlin.math.abs(u))} sats unconfirmed", style = Brand.small, color = c.brass, modifier = Modifier.padding(top = 4.dp))
                }
            }
            SyncChip(w, ctx)
            if (!BitcoinStore.syncBusy) BitcoinStore.syncError?.let { Text(it, style = Brand.small, color = c.danger) }
            ChipsRow(d, v, showLow, { showLow = !showLow }, showExposed, { showExposed = !showExposed })
            if (showInfo) InfoPanel(w, d, ctx, clip)
            if (showLow && d?.addresses != null && v != null) LowPanel(d, v)
            if (showExposed && (v?.exposedCoins?.isNotEmpty() == true)) ExposedPanel(v) { ids ->
                move = MoveReq(ids, v!!.nextReceive); tab = 2; showExposed = false
            }
            val tabs = listOf("History", "Receive", "Send", "Coins")
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                tabs.forEachIndexed { i, title -> Tab(title, active = tab == i, Modifier.weight(1f)) { if (i != tab) { move = null; bump = null }; tab = i } }
            }
            when (tab) {
                0 -> HistoryTab(w, d, v, ctx) { st -> bump = st; move = null; tab = 2 }
                1 -> ReceiveTab(d, v)
                2 -> if (d != null && v != null) BtcSend(w, d, v, move, bump) { move = null; bump = null; tab = 0 }
                     else Card { Text("Read the wallet from a server first, then you can build a payment.", style = Brand.body, color = c.grey) }
                else -> CoinsTab(v)
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

private val syncTimeFmt = SimpleDateFormat("d MMM, HH:mm", Locale.UK)
private val rowTimeFmt = SimpleDateFormat("d MMM yyyy, HH:mm", Locale.UK)

private fun syncedText(w: BitcoinWallet): String {
    if (w.data.syncedAt == 0) return "Not read from a server yet"
    return "Read " + syncTimeFmt.format(Date(w.data.syncedAt * 1000L)) + (if (w.data.tip > 0) "  ·  block ${w.data.tip}" else "")
}

/** The read status, tappable to read the wallet again. */
@Composable
private fun SyncChip(w: BitcoinWallet, ctx: android.content.Context) {
    val c = Brand.c
    val s = BitcoinStore
    val label = if (s.syncBusy) (s.syncNote ?: "Reading…") else syncedText(w)
    Box(
        Modifier.clip(RoundedCornerShape(50)).border(1.dp, c.line, RoundedCornerShape(50))
            .clickable(enabled = !s.syncBusy) { s.syncOpen(ctx) }.padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Glyph.Refresh, c.brass, 15.dp)
            Text(label, style = Brand.small, color = c.grey, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** The address-left and exposed-coin chips under the balance. */
@Composable
private fun ChipsRow(d: Descriptor?, v: WalletView?, lowOpen: Boolean, toggleLow: () -> Unit, expOpen: Boolean, toggleExp: () -> Unit) {
    val set = d?.addresses
    val exposed = if (d?.isVault == true) 0 else (v?.exposedCoins?.size ?: 0)
    if (set == null && exposed == 0) return
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (set != null && v != null) {
            val left = set.unused(false, v.nextReceive)
            val low = left < AddressSet.LOW_RECEIVE || set.unused(true, v.nextChange) < AddressSet.LOW_CHANGE
            Chip(if (left == 1) "1 address left" else "$left addresses left", alert = low, open = lowOpen, onClick = toggleLow)
        }
        if (exposed > 0) Chip(if (exposed == 1) "1 coin exposed" else "$exposed coins exposed", alert = true, open = expOpen, onClick = toggleExp)
    }
}

@Composable
private fun Chip(text: String, alert: Boolean, open: Boolean, onClick: () -> Unit) {
    val c = Brand.c
    val tint = if (alert) c.danger else c.brass
    val edge = if (alert) c.danger.copy(alpha = 0.45f) else c.line
    Box(
        Modifier.clip(RoundedCornerShape(50)).background(c.card).border(1.dp, edge, RoundedCornerShape(50))
            .clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 11.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.size(7.dp).clip(CircleShape).background(tint))
            Text(text, style = Brand.font(13, FontWeight.SemiBold), color = c.ink, maxLines = 1)
            Icon(Glyph.Down, c.grey, 14.dp, Modifier.rotate(if (open) 180f else 0f))
        }
    }
}

@Composable
private fun InfoPanel(w: BitcoinWallet, d: Descriptor?, ctx: android.content.Context, clip: androidx.compose.ui.platform.ClipboardManager) {
    val c = Brand.c
    Card {
        SectionLabel("Wallet details")
        Spacer(Modifier.height(8.dp))
        InfoRow("Name", w.name)
        InfoRow("Kind", kindName(d))
        InfoRow("KEY fingerprint", d?.fingerprint?.hex() ?: "")
        d?.vault?.let { InfoRow("Vault level", "${it.level}" + (if (it.tagged) " (V2)" else "")) }
        Spacer(Modifier.height(10.dp))
        Text("Descriptor", style = Brand.small, color = c.grey)
        Text(w.descriptor, style = Brand.font(12).copy(fontFamily = FontFamily.Monospace), color = c.ink, modifier = Modifier.padding(top = 4.dp))
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SmallButton("Copy descriptor") { clip.setText(AnnotatedString(w.descriptor)) }
            SmallButton("Remove wallet") { BitcoinStore.remove(w, ctx) }
        }
        Spacer(Modifier.height(8.dp))
        Text("Watch-only. The KEY holds the keys and signs by QR, with its radios off.", style = Brand.small, color = c.grey)
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    val c = Brand.c
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text(label, style = Brand.small, color = c.grey, modifier = Modifier.width(130.dp))
        Text(value, style = Brand.small, color = c.ink, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun LowPanel(d: Descriptor, v: WalletView) {
    val c = Brand.c
    val set = d.addresses ?: return
    val k = set.nextBatch
    Card {
        SectionLabel("Addresses")
        Spacer(Modifier.height(6.dp))
        Text("This wallet holds the addresses the KEY has sent, not the key that makes them. When it runs low, add the next batch.", style = Brand.body, color = c.grey)
        Spacer(Modifier.height(8.dp))
        Text("On the KEY: BITCOIN, Wallets, Single-sig, Send addresses, then batch ${k} (addresses ${k * 100} to ${k * 100 + 99}). Scan it from Add a wallet, Single sig (private). It merges with this wallet.", style = Brand.small, color = c.grey)
    }
}

@Composable
private fun ExposedPanel(v: WalletView, onMove: (Set<String>) -> Unit) {
    val c = Brand.c
    Card {
        SectionLabel("Exposed coins")
        Spacer(Modifier.height(6.dp))
        Text("These sit on addresses this wallet has already spent from, so the public key behind them is on the chain for anyone to read.", style = Brand.body, color = c.grey)
        Spacer(Modifier.height(8.dp))
        val exposed = v.exposedCoins.sortedByDescending { it.value }
        for (coin in exposed) {
            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                Text("${Amount.btc(coin.value)} BTC", style = Brand.small, color = c.ink, modifier = Modifier.weight(1f))
                Text((if (coin.change) "change " else "receive ") + coin.index, style = Brand.small, color = c.grey)
            }
        }
        Spacer(Modifier.height(12.dp))
        // The KEY signs 8 inputs at most, so move at most the 8 largest in one go.
        val take = exposed.take(8).map { it.id }.toSet()
        BrandButton(if (exposed.size > 8) "MOVE THE 8 LARGEST TO A FRESH ADDRESS" else "MOVE TO A FRESH ADDRESS") { onMove(take) }
    }
}

private fun openTx(ctx: android.content.Context, txid: String) {
    runCatching {
        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://mempool.space/tx/$txid")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

@Composable
private fun HistoryTab(w: BitcoinWallet, d: Descriptor?, v: WalletView?, ctx: android.content.Context, onBump: (Spend.Stuck) -> Unit) {
    val c = Brand.c
    val clip = LocalClipboardManager.current
    if (v == null || v.rows.isEmpty()) {
        Card { Text("No transactions yet. Receive shows an address to pay into.", style = Brand.body, color = c.grey) }
        return
    }
    SectionLabel("History")
    Card(padding = 0.dp) {
        v.rows.forEachIndexed { i, row ->
            if (i > 0) Hairline()
            var open by remember(w.id, row.txid) { mutableStateOf(false) }
            val stuck = if (d != null) runCatching { Spend.stuck(d, w.data, row.txid) }.getOrNull() else null
            Box {
                TxRow(row) { open = true }
                DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                    DropdownMenuItem(text = { Text("Open on mempool.space") }, onClick = { open = false; openTx(ctx, row.txid) })
                    DropdownMenuItem(text = { Text("Copy transaction id") }, onClick = { open = false; clip.setText(AnnotatedString(row.txid)) })
                    if (stuck != null) DropdownMenuItem(text = { Text("Bump fee") }, onClick = { open = false; onBump(stuck) })
                }
            }
        }
    }
    Text("Tap a transaction for a menu. mempool.space is a public site that then sees the lookup.", style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 8.dp))
}

@Composable
private fun ReceiveTab(d: Descriptor?, v: WalletView?) {
    val c = Brand.c
    val clip = LocalClipboardManager.current
    val index = if (d?.isVault == true) 0L else (v?.nextReceive ?: 0L)
    val address = d?.address(false, index)
    if (address == null) {
        Card { Text("No receive address available. For an address-only wallet, fetch a batch of addresses from the KEY first.", style = Brand.body, color = c.grey) }
        return
    }
    SectionLabel("Receive")
    QrImage(address, Modifier.padding(horizontal = 24.dp))
    Card {
        Text(if (d?.isVault == true) "The vault's one deposit address" else "Address ${index}", style = Brand.small, color = c.grey)
        Spacer(Modifier.height(6.dp))
        Text(address, style = Brand.font(14).copy(fontFamily = FontFamily.Monospace), color = c.ink)
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SmallButton("Copy address") { clip.setText(AnnotatedString(address)) }
        }
        if (d?.isVault == true) {
            Spacer(Modifier.height(10.dp))
            Text("Pay this address once. A quantum vault is opened a single time.", style = Brand.small, color = c.brass)
        }
    }
}

@Composable
private fun CoinsTab(v: WalletView?) {
    val c = Brand.c
    if (v == null || v.coins.isEmpty()) { Card { Text("No coins yet.", style = Brand.body, color = c.grey) }; return }
    val exposed = v.coins.count { it.exposed }
    SectionLabel("Coins (${v.coins.size})")
    if (exposed > 0) Text("$exposed on an address the chain has already seen a key for.", style = Brand.small, color = c.brass)
    Card(padding = 0.dp) {
        v.coins.forEachIndexed { i, coin ->
            if (i > 0) Hairline()
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("${Amount.btc(coin.value)} BTC", style = Brand.font(15, FontWeight.SemiBold), color = c.ink)
                    Text((if (coin.change) "change " else "receive ") + coin.index + (if (coin.height == 0) "  ·  unconfirmed" else ""), style = Brand.small, color = c.grey)
                }
                if (coin.exposed) Pill("EXPOSED", Tone.Warn)
            }
        }
    }
}

@Composable
private fun SmallButton(label: String, onClick: () -> Unit) {
    val c = Brand.c
    Box(
        Modifier.clip(RoundedCornerShape(10.dp)).background(c.card).border(1.dp, c.line, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) { Text(label, style = Brand.font(13, FontWeight.SemiBold), color = c.brass) }
}

@Composable
private fun Tab(title: String, active: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val c = Brand.c
    Box(
        modifier.clip(RoundedCornerShape(12.dp)).background(if (active) c.brassFill else c.card)
            .then(if (active) Modifier else Modifier.border(1.dp, c.line, RoundedCornerShape(12.dp)))
            .clickable(onClick = onClick).padding(vertical = 11.dp),
        contentAlignment = Alignment.Center,
    ) { Text(title, style = Brand.font(13, FontWeight.SemiBold), color = if (active) c.onBrass else c.grey, maxLines = 1) }
}

/** A row's small round icon: a clock while it waits for a block, then the arrow in or out. */
@Composable
private fun DirIcon(waiting: Boolean, incoming: Boolean) {
    val c = Brand.c
    val tint = if (waiting) c.brass else if (incoming) c.good else c.ink
    Box(Modifier.size(30.dp).clip(CircleShape).background(c.bg), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(16.dp)) {
            val u = size.width / 24f
            val w = 2f * u
            fun line(a: Float, b: Float, x: Float, y: Float) = drawLine(tint, Offset(a * u, b * u), Offset(x * u, y * u), strokeWidth = w, cap = StrokeCap.Round)
            when {
                waiting -> { drawCircle(tint, 8f * u, Offset(12f * u, 12f * u), style = Stroke(w)); line(12f, 12f, 12f, 7.5f); line(12f, 12f, 15.5f, 13.5f) }
                incoming -> { line(17f, 7f, 7f, 17f); line(7f, 17f, 13f, 17f); line(7f, 17f, 7f, 11f) }      // down-left
                else -> { line(7f, 17f, 17f, 7f); line(17f, 7f, 11f, 7f); line(17f, 7f, 17f, 13f) }           // up-right
            }
        }
    }
}

@Composable
private fun TxRow(row: WalletView.Row, onClick: () -> Unit) {
    val c = Brand.c
    val waiting = row.height == 0
    val incoming = row.delta >= 0
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        DirIcon(waiting, incoming)
        Column(Modifier.weight(1f)) {
            Text(
                if (waiting) "Unconfirmed" else (row.time?.let { rowTimeFmt.format(Date(it * 1000L)) } ?: "Confirmed"),
                style = Brand.font(15, FontWeight.SemiBold), color = if (waiting) c.brass else c.ink, maxLines = 1,
            )
            Text(
                if (waiting) "Waiting for a block" else if (row.confirmations < 6) "${row.confirmations} of 6 confirmations" else row.txid.take(10) + "…",
                style = Brand.small, color = c.grey, maxLines = 1,
            )
            if (row.changeNotHeld) Text("change not held", style = Brand.small, color = c.danger)
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(
                (if (incoming) "+" else "−") + Amount.btc(if (incoming) row.delta else -row.delta),
                style = Brand.font(15, FontWeight.SemiBold), color = if (incoming) c.good else c.ink,
            )
            row.fee?.let { Text("fee ${Amount.sats(it)}", style = Brand.small, color = c.grey) }
        }
    }
}

// ---- Add a wallet: scan the KEY's export, or paste a descriptor

/** Which kind of wallet the scan should produce, so a scanned code is read the right way. */
private enum class AddKind { Xpub, Private, Vault }

private fun offered(s: Scanned): List<Exchange.OfferedKey> = when (s) {
    is Scanned.Text -> Exchange.keys(s.text)
    is Scanned.Ur -> Exchange.keys(s.type, s.cbor)
}

/** The bytes carried by a UR of type "bytes" (the CBOR unwrapped), or null for any other scan. */
private fun urBytes(s: Scanned): ByteArray? =
    (s as? Scanned.Ur)?.takeIf { it.type == "bytes" }?.let { URCBOR.decode(it.cbor)?.data }

@Composable
private fun BtcAddWallet() {
    val c = Brand.c
    val ctx = LocalContext.current
    var scanning by remember { mutableStateOf<AddKind?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var paste by remember { mutableStateOf("") }

    fun opened(w: BitcoinWallet) { BitcoinStore.adding = false; BitcoinStore.open = w }

    fun handle(kind: AddKind, s: Scanned) {
        scanning = null
        when (kind) {
            AddKind.Xpub -> {
                val k = offered(s).firstOrNull { !it.multisig }
                if (k == null) { problem = "That code has no account key in it. On the KEY: BITCOIN, Wallets, Export xpub."; return }
                opened(BitcoinStore.add("Favilla KEY", Descriptor.wpkh(k.key), ctx))
            }
            AddKind.Private -> {
                // The KEY sends address batches as UR "bytes": unwrap the CBOR, then read the FVAB payload.
                val raw = urBytes(s)
                val set = if (raw != null && raw.size >= 4 && String(raw.copyOfRange(0, 4), Charsets.US_ASCII) == "FVAB")
                    runCatching { AddressSet.fvab(raw) }.getOrNull() else null
                if (set == null) { problem = "That isn't an address batch from the KEY. On the KEY: BITCOIN, Wallets, Single-sig, Send addresses."; return }
                opened(BitcoinStore.addBatch(set, ctx))
            }
            AddKind.Vault -> {
                val raw = urBytes(s)
                val lock = if (raw != null && raw.size >= 4 && String(raw.copyOfRange(0, 4), Charsets.US_ASCII) == "FVPL")
                    runCatching { VaultLock.read(raw, VaultLock.keyLevels + VaultLock.keyLevelsV2) }.getOrNull() else null
                if (lock == null) { problem = "That isn't a vault's public lock from the KEY. On the KEY: BITCOIN, Wallets, Single-sig, Quantum vault, Show a vault."; return }
                opened(BitcoinStore.addVault(lock, ctx))
            }
        }
    }

    if (scanning != null) {
        val kind = scanning!!
        BtcScanner(
            prompt = when (kind) {
                AddKind.Xpub -> "Point the camera at the KEY's account key code."
                AddKind.Private -> "Point the camera at the KEY's addresses code."
                AddKind.Vault -> "Point the camera at the vault's public lock code."
            },
            onCancel = { scanning = null },
            onResult = { handle(kind, it) },
        )
        return
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        TopBar(left = { BackButton("Back") { BitcoinStore.adding = false } })
        Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("Add a wallet", style = Brand.headline, color = c.ink, modifier = Modifier.padding(top = 8.dp, bottom = 2.dp))
            Text("On the KEY, open BITCOIN and show the wallet you want to watch, then scan its code.", style = Brand.body, color = c.grey)
            problem?.let { Card { Text(it, style = Brand.body, color = c.danger) } }
            SectionLabel("From the KEY", Modifier.padding(top = 6.dp))
            Card(padding = 0.dp) {
                AddRow("Single sig (private)", "Numbered addresses from the KEY; no xpub leaves it") { problem = null; scanning = AddKind.Private }
                Hairline(); AddRow("Single sig (xpub)", "The account key; shows every address at once") { problem = null; scanning = AddKind.Xpub }
                Hairline(); AddRow("Quantum vault", "A vault's public lock, to watch and spend once") { problem = null; scanning = AddKind.Vault }
                Hairline(); AddRowSoon("Multisig", "A cosigner key, to build the wallet with others")
            }
            SectionLabel("Or paste a descriptor", Modifier.padding(top = 6.dp))
            Card {
                PasteField(paste) { paste = it }
                Spacer(Modifier.height(12.dp))
                SmallButton("Add from text") {
                    problem = null
                    val t = paste.trim()
                    val d = Descriptor.parse(t)
                    val cfg = if (d == null) Exchange.descriptorFromMultisigConfig(t) else null
                    when {
                        d != null -> opened(BitcoinStore.add("", d, ctx))
                        cfg != null -> opened(BitcoinStore.add(cfg.first, cfg.second, ctx))
                        else -> problem = "That isn't a descriptor or a multisig config this app can read."
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun AddRow(title: String, sub: String, onClick: () -> Unit) {
    val c = Brand.c
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = Brand.font(16, FontWeight.SemiBold), color = c.ink)
            Text(sub, style = Brand.small, color = c.grey)
        }
        Icon(Glyph.Chevron, c.grey, 18.dp)
    }
}

@Composable
private fun AddRowSoon(title: String, sub: String) {
    val c = Brand.c
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = Brand.font(16, FontWeight.SemiBold), color = c.grey)
            Text(sub, style = Brand.small, color = c.grey)
        }
        Pill("SOON", Tone.Quiet)
    }
}

@Composable
private fun PasteField(value: String, onChange: (String) -> Unit) {
    val c = Brand.c
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(c.bg).border(1.dp, c.line, RoundedCornerShape(10.dp)).padding(12.dp)) {
        BasicTextField(
            value = value, onValueChange = onChange,
            textStyle = Brand.font(13).copy(fontFamily = FontFamily.Monospace, color = c.ink),
            cursorBrush = SolidColor(c.brass),
            modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp),
            decorationBox = { inner ->
                Box {
                    if (value.isEmpty()) Text("wpkh([..]xpub.../<0;1>/*)#...", style = Brand.font(13).copy(fontFamily = FontFamily.Monospace), color = c.faint)
                    inner()
                }
            },
        )
    }
}
