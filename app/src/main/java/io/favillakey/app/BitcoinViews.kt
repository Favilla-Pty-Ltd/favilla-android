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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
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
import io.favillakey.protocol.Amount
import io.favillakey.protocol.Descriptor
import io.favillakey.protocol.WalletView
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
    val label = BitcoinStore.currency.ifEmpty { "No currency" }
    Box(
        Modifier.clip(RoundedCornerShape(50)).background(c.card).border(1.dp, c.line, RoundedCornerShape(50)).padding(horizontal = 14.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) { Text(label, style = Brand.font(13, FontWeight.SemiBold), color = c.grey, maxLines = 1) }
}

// ---- A wallet's page

@Composable
private fun BtcWalletPage(w: BitcoinWallet) {
    val c = Brand.c
    val d = w.parsed
    val v = BitcoinStore.view(w)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        TopBar(left = { BackButton("Back to wallets") { BitcoinStore.open = null } })
        Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    KindIcon(kindOf(d), c.brass, 22.dp)
                    Text(w.name, style = Brand.font(18, FontWeight.Bold), color = c.ink)
                }
                Text(kindName(d), style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 2.dp))
                Spacer(Modifier.height(16.dp))
                Text("${Amount.btc(v?.balance ?: 0L)} BTC", style = Brand.font(34, FontWeight.Bold), color = c.ink)
                BitcoinStore.fiat(v?.balance ?: 0L)?.let { Text(it, style = Brand.body, color = c.grey, modifier = Modifier.padding(top = 2.dp)) }
                if ((v?.unconfirmed ?: 0L) != 0L)
                    Text("${Amount.btc(v!!.unconfirmed)} BTC unconfirmed", style = Brand.small, color = c.brass, modifier = Modifier.padding(top = 4.dp))
            }
            // The tabs. History is shown; Receive/Send/Coins come next.
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                Tab("History", active = true, Modifier.weight(1f)) {}
                Tab("Receive", active = false, Modifier.weight(1f)) {}
                Tab("Send", active = false, Modifier.weight(1f)) {}
                Tab("Coins", active = false, Modifier.weight(1f)) {}
            }
            if (v == null || v.rows.isEmpty()) {
                Card { Text("No transactions yet.", style = Brand.body, color = c.grey) }
            } else {
                SectionLabel("History")
                Card(padding = 0.dp) {
                    v.rows.forEachIndexed { i, row ->
                        if (i > 0) Hairline()
                        TxRow(row)
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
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

private val dateFmt = SimpleDateFormat("d MMM yyyy", Locale.UK)

@Composable
private fun TxRow(row: WalletView.Row) {
    val c = Brand.c
    val incoming = row.delta >= 0
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(if (incoming) "Received" else "Sent", style = Brand.font(15, FontWeight.SemiBold), color = c.ink)
            Text(
                if (row.height == 0) "Unconfirmed" else (row.time?.let { dateFmt.format(Date(it * 1000L)) } ?: "In a block") + "  ·  ${row.confirmations} conf",
                style = Brand.small, color = if (row.height == 0) c.brass else c.grey,
            )
            if (row.changeNotHeld) Text("Change not held on this phone", style = Brand.small, color = c.brass)
        }
        Text(
            (if (incoming) "+" else "−") + Amount.btc(if (incoming) row.delta else -row.delta),
            style = Brand.font(15, FontWeight.SemiBold), color = if (incoming) c.good else c.ink,
        )
    }
}

// ---- Add a wallet (first slice: the entry points, scanning comes with the QR views)

@Composable
private fun BtcAddWallet() {
    val c = Brand.c
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        TopBar(left = { BackButton("Back") { BitcoinStore.adding = false } })
        Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("Add a wallet", style = Brand.headline, color = c.ink, modifier = Modifier.padding(top = 8.dp, bottom = 2.dp))
            Text("On the KEY, open BITCOIN and show the wallet you want to watch. Scanning its code is coming in the next build.", style = Brand.body, color = c.grey)
            SectionLabel("From the KEY", Modifier.padding(top = 6.dp))
            Card(padding = 0.dp) {
                AddRow("Single sig (private)", "Numbered addresses from the KEY; no xpub leaves it")
                Hairline(); AddRow("Single sig (xpub)", "The account key; shows every address at once")
                Hairline(); AddRow("Multisig", "A cosigner key, to build the wallet with others")
                Hairline(); AddRow("Quantum vault", "A vault's public lock, to watch and spend once")
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun AddRow(title: String, sub: String) {
    val c = Brand.c
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = Brand.font(16, FontWeight.SemiBold), color = c.ink)
            Text(sub, style = Brand.small, color = c.grey)
        }
        Pill("SOON", Tone.Quiet)
    }
}
