// BitcoinViews.kt - BITCOIN mode's screens: the home page of wallets, and a
// wallet's own page (balance, address, history). Watch-only; the KEY signs by
// QR. Twin of favilla-ios App/Bitcoin/BitcoinViews.swift (first slice: home +
// wallet page; receive/send/coins/add and the vault pages follow).
package io.favillakey.app

import androidx.activity.compose.BackHandler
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
import androidx.compose.runtime.LaunchedEffect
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
import io.favillakey.protocol.BIP32Path
import io.favillakey.protocol.Descriptor
import io.favillakey.protocol.DescriptorKey
import io.favillakey.protocol.Exchange
import io.favillakey.protocol.Spend
import io.favillakey.protocol.URCBOR
import io.favillakey.protocol.VaultLock
import io.favillakey.protocol.WalletSync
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

// A quantum vault's state, as the iPhone app shows it (VaultState): a vault
// takes one deposit and opens once.
private enum class VState { Ready, Arriving, Loaded, Open, Spent }

private fun vaultState(w: BitcoinWallet, v: WalletView?): VState? {
    if (w.parsed?.isVault != true || w.data.syncedAt <= 0 || v == null) return null
    return when {
        v.rows.isEmpty() -> VState.Ready
        v.coins.isEmpty() -> VState.Spent
        w.vaultTx != null -> VState.Open
        v.coins.any { it.height == 0 } -> VState.Arriving
        else -> VState.Loaded
    }
}

private fun vStateWord(s: VState) = when (s) {
    VState.Ready -> "READY"; VState.Arriving -> "ARRIVING"; VState.Loaded -> "LOADED"; VState.Open -> "OPEN, NOT SENT"; VState.Spent -> "SPENT"
}
private fun vStateLine(s: VState) = when (s) {
    VState.Ready -> "Empty. Takes one deposit."
    VState.Arriving -> "A deposit is waiting for a block."
    VState.Loaded -> "Holding its coin. Opens once."
    VState.Open -> "The KEY has opened it. Send the payment now."
    VState.Spent -> "Opened and spent. Do not pay into it again."
}
@Composable
private fun vStateTint(s: VState) = when (s) {
    VState.Ready, VState.Arriving -> Brand.c.brass; VState.Loaded -> Brand.c.good; VState.Open -> Brand.c.danger; VState.Spent -> Brand.c.grey
}
private fun vStateFilled(s: VState) = s == VState.Loaded || s == VState.Open

@Composable
private fun VaultPill(s: VState) {
    val tint = vStateTint(s)
    Box(
        Modifier.clip(RoundedCornerShape(50))
            .then(if (vStateFilled(s)) Modifier.background(tint.copy(alpha = 0.16f)) else Modifier)
            .border(1.dp, tint.copy(alpha = if (s == VState.Spent) 0.5f else 0.9f), RoundedCornerShape(50))
            .padding(horizontal = 9.dp, vertical = 3.dp),
    ) { Text(vStateWord(s), style = Brand.font(10, FontWeight.Bold, 1.4), color = tint, maxLines = 1) }
}

// The wallet-kind symbols, the exact Lucide-based set the iPhone app draws
// (scripts/make_btc_icons.py there): drawable/btc_key, _key_shield, _key_ring, _vault.
private fun kindDrawable(kind: Kind): Int = when (kind) {
    Kind.Xpub -> R.drawable.btc_key
    Kind.Private -> R.drawable.btc_key_shield
    Kind.Multisig -> R.drawable.btc_key_ring
    Kind.Vault -> R.drawable.btc_vault
}

@Composable
private fun KindIcon(kind: Kind, tint: Color, size: Dp = 26.dp) {
    androidx.compose.material3.Icon(
        painter = androidx.compose.ui.res.painterResource(kindDrawable(kind)),
        contentDescription = null, tint = tint,
        modifier = Modifier.size(if (kind == Kind.Vault) size else size * 0.82f),
    )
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
    // Keep a live line to the server open while BITCOIN is on screen and the app is in front.
    val owner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(owner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            when (e) {
                androidx.lifecycle.Lifecycle.Event.ON_RESUME -> BitcoinLive.start(ctx)
                androidx.lifecycle.Lifecycle.Event.ON_PAUSE -> BitcoinLive.stop()
                else -> {}
            }
        }
        owner.lifecycle.addObserver(obs)
        BitcoinLive.start(ctx)
        onDispose { owner.lifecycle.removeObserver(obs); BitcoinLive.stop() }
    }
    when {
        s.infoFor != null -> WalletInfoPage(s.infoFor!!)
        s.open != null -> BtcWalletPage(s.open!!)
        s.adding -> BtcAddWallet()
        else -> BtcHome(m)
    }
}

@Composable
private fun BtcHome(m: AppModel) {
    val c = Brand.c
    BitcoinStore.rev                                   // refresh balances when a wallet's data changes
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
            Spacer(Modifier.height(4.dp))
            BtcSettings()
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun BtcSettings() {
    val c = Brand.c
    val ctx = LocalContext.current
    val s = BitcoinStore
    var showServer by remember { mutableStateOf(false) }
    var currencyOpen by remember { mutableStateOf(false) }
    var serverNoteOpen by remember { mutableStateOf(false) }
    var updatesNoteOpen by remember { mutableStateOf(false) }

    SectionLabel("Settings")
    // Server
    Card {
        Text("Server", style = Brand.small, color = c.grey)
        Spacer(Modifier.height(4.dp))
        Text(if (s.usingPublic) "Public" else (s.server?.text ?: ""), style = Brand.font(16, FontWeight.SemiBold), color = c.ink)
        Spacer(Modifier.height(4.dp))
        LinkText(if (serverNoteOpen) "Hide about the server" else "About the server") { serverNoteOpen = !serverNoteOpen }
        if (serverNoteOpen) Text(
            if (s.usingPublic) "Balances and history come from a public Electrum server (the ones Sparrow lists). It sees which addresses are this wallet's, though never a key. Your own server keeps that to yourself."
            else "Balances and history come from your own Electrum server.",
            style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 4.dp),
        )
        Spacer(Modifier.height(8.dp))
        LinkText(if (s.usingPublic) "Use my own server" else "Change the server") { showServer = true }
    }
    // Currency
    Card {
        Text("Currency", style = Brand.small, color = c.grey)
        Spacer(Modifier.height(6.dp))
        Box {
            Row(Modifier.clickable { currencyOpen = true }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(if (s.currency.isEmpty()) "None: bitcoin and sats only" else s.currency, style = Brand.font(16, FontWeight.SemiBold), color = c.ink)
                Icon(Glyph.Down, c.brass, 16.dp)
            }
            DropdownMenu(expanded = currencyOpen, onDismissRequest = { currencyOpen = false }) {
                DropdownMenuItem(text = { Text("None") }, onClick = { currencyOpen = false; s.setCurrency("", ctx) })
                for (cur in BitcoinStore.currencies) DropdownMenuItem(text = { Text(cur) }, onClick = { currencyOpen = false; s.setCurrency(cur, ctx) })
            }
        }
        if (s.currency.isNotEmpty()) {
            val one = s.fiat(100_000_000L)
            if (one != null) Text("1 BTC is $one, from mempool.space.", style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 6.dp))
            s.priceProblem?.let { Text(it, style = Brand.small, color = c.danger, modifier = Modifier.padding(top = 4.dp)) }
            Text("The price comes from mempool.space's public price list. The request names no wallet and no address.", style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 4.dp))
        } else {
            Text("Choose one to see amounts in it and to type a payment in it.", style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 6.dp))
        }
    }
    // Updates
    var bg by remember { mutableStateOf(BitcoinBackground.isOn(ctx)) }
    val notifPerm = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { }
    Card {
        Text("Updates", style = Brand.small, color = c.grey)
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.size(8.dp).clip(RoundedCornerShape(50)).background(if (s.live) c.good else c.faint))
            Text(if (s.live) "Live while open" else if (s.wallets.isEmpty()) "Starts with your first wallet" else "Connecting", style = Brand.font(16, FontWeight.SemiBold), color = c.ink)
        }
        LinkText(if (updatesNoteOpen) "Hide about updates" else "About updates") { updatesNoteOpen = !updatesNoteOpen }
        if (updatesNoteOpen) Text("While BITCOIN is on the screen the server tells this phone the moment a payment arrives or confirms, as Sparrow does. Nothing to press.", style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 4.dp))
        Spacer(Modifier.height(12.dp)); Hairline(); Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Check in the background too", style = Brand.font(16, FontWeight.SemiBold), color = c.ink)
                Text("When Favilla is closed, Android checks now and then and notifies you if a wallet changed (it names the wallet, never an amount). It asks your own server, no outside one; Android decides how often, so it can be hours apart.", style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 2.dp))
            }
            androidx.compose.material3.Switch(
                checked = bg,
                onCheckedChange = { on ->
                    if (on && android.os.Build.VERSION.SDK_INT >= 33) notifPerm.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                    BitcoinBackground.turn(ctx, on); bg = on
                },
                colors = androidx.compose.material3.SwitchDefaults.colors(checkedTrackColor = c.brassFill, checkedThumbColor = c.onBrass),
            )
        }
    }
    LaunchedEffect(Unit) { s.refreshPrice() }
    if (showServer) ServerDialog(onClose = { showServer = false })
}

@Composable
private fun ServerDialog(onClose: () -> Unit) {
    val c = Brand.c
    val ctx = LocalContext.current
    val s = BitcoinStore
    var text by remember { mutableStateOf(if (s.usingPublic) "" else (s.server?.text ?: "")) }
    var problem by remember { mutableStateOf<String?>(null) }
    androidx.compose.ui.window.Dialog(onDismissRequest = onClose) {
        Column(
            Modifier.clip(RoundedCornerShape(18.dp)).background(c.bg).padding(20.dp).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text("Electrum server", style = Brand.headline, color = c.ink)
            Text("The wallet reads its transactions from an Electrum server, as Sparrow does. Enter your own (Fulcrum, electrs or ElectrumX on your node) as host:port. Port 50002 with TLS is assumed.", style = Brand.small, color = c.grey)
            Field("Your server", text, { text = it }, hint = "node.example.com:50002")
            problem?.let { Text(it, style = Brand.small, color = c.danger) }
            BrandButton("USE THIS SERVER", enabled = text.isNotBlank()) {
                val sv = ElectrumServer.parse(text)
                if (sv == null) problem = "That isn't a server address. Write it as host:port."
                else { s.setServer(sv, ctx); onClose() }
            }
            if (!s.usingPublic) BrandButton("GO BACK TO A PUBLIC SERVER", filled = false) { s.setServer(null, ctx); onClose() }
            Text("A server that signs its own certificate is remembered the first time and refused if it ever shows a different one. Whatever the server says, every transaction is checked against its id, and nothing is signed without the KEY showing it to you.", style = Brand.small, color = c.grey)
            BrandButton("CLOSE", filled = false) { onClose() }
        }
    }
}

@Composable
private fun LinkText(label: String, onClick: () -> Unit) {
    Text(label, style = Brand.font(15, FontWeight.SemiBold), color = Brand.c.brass, modifier = Modifier.clickable(onClick = onClick))
}

@Composable
private fun WalletRow(w: BitcoinWallet, onClick: () -> Unit) {
    val c = Brand.c
    val d = w.parsed
    val v = BitcoinStore.view(w)
    val balance = v?.balance ?: 0L
    val state = vaultState(w, v)
    val spent = state == VState.Spent
    Card(padding = 0.dp) {
        Row(
            Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(c.bg).border(1.dp, c.line, RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
                KindIcon(kindOf(d), if (spent) c.grey else c.brass)
            }
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(w.name, style = Brand.font(16, FontWeight.SemiBold), color = if (spent) c.grey else c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    state?.let { VaultPill(it) }
                }
                Text(state?.let { vStateLine(it) } ?: kindName(d), style = Brand.small, color = if (state == VState.Open) c.danger else c.grey, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (!spent) Column(horizontalAlignment = Alignment.End) {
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
    BitcoinStore.rev                                   // subscribe to data changes only (not the fast status ticks)
    val v = BitcoinStore.view(w)
    var tab by remember(w.id) { mutableStateOf(0) }
    var move by remember(w.id) { mutableStateOf<MoveReq?>(null) }
    var bump by remember(w.id) { mutableStateOf<Spend.Stuck?>(null) }
    var showLow by remember(w.id) { mutableStateOf(false) }
    var showExposed by remember(w.id) { mutableStateOf(false) }
    var scanningBatch by remember(w.id) { mutableStateOf(false) }
    var batchProblem by remember(w.id) { mutableStateOf<String?>(null) }
    // Read the wallet from a server the first time it is opened (unless it is a demo wallet); get the price for fiat.
    // Show the last-read data at once (it is cached); refresh from a server only if it has never been read or is
    // stale. Live updates keeps it current while the page is on screen, so re-reading on every open is unneeded churn.
    androidx.compose.runtime.LaunchedEffect(w.id) {
        val stale = w.data.syncedAt == 0 || (System.currentTimeMillis() / 1000).toInt() - w.data.syncedAt > 120
        if (stale) BitcoinStore.syncOpen(ctx)
        BitcoinStore.refreshPrice()
    }

    if (scanningBatch) {
        val k = d?.addresses?.nextBatch ?: 0L
        BtcScanner(
            prompt = "On the KEY: BITCOIN, Wallets, Single-sig, Send addresses, batch ${k * 100} to ${k * 100 + 99}. Scan its code.",
            onCancel = { scanningBatch = false },
            onResult = { s ->
                scanningBatch = false
                val raw = urBytes(s)
                val set = if (raw != null && raw.size >= 4 && String(raw.copyOfRange(0, 4), Charsets.US_ASCII) == "FVAB")
                    runCatching { AddressSet.fvab(raw) }.getOrNull() else null
                val held = d?.addresses
                when {
                    set == null -> batchProblem = "That isn't an address batch from the KEY. On the KEY: BITCOIN, Wallets, Single-sig, Send addresses."
                    held == null || !set.fingerprint.contentEquals(held.fingerprint) -> batchProblem = "That batch is from a different KEY, so it does not belong to this wallet."
                    else -> { batchProblem = null; BitcoinStore.addBatch(set, ctx); BitcoinStore.invalidateView(w.id); BitcoinStore.syncOpen(ctx) }
                }
            },
        )
        return
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        TopBar(
            left = { BackButton("Back to wallets") { BitcoinStore.clearSyncStatus(); BitcoinStore.open = null } },
            right = { RoundButton(label = "Wallet details", onClick = { BitcoinStore.infoFor = w }) { Icon(Glyph.Info, c.brass, 20.dp) } },
        )
        Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    KindIcon(kindOf(d), c.brass, 22.dp)
                    Text(w.name, style = Brand.font(18, FontWeight.Bold), color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Text(kindName(d) + "  ·  KEY ${d?.fingerprint?.hex() ?: ""}", style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 2.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                vaultState(w, v)?.let {
                    Spacer(Modifier.height(8.dp))
                    VaultPill(it)
                    Text(vStateLine(it), style = Brand.small, color = if (it == VState.Open) c.danger else c.grey, modifier = Modifier.padding(top = 4.dp))
                }
                Spacer(Modifier.height(14.dp))
                // The amount with a smaller brass BTC beside it, on one baseline (as on iPhone).
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(Amount.btc(v?.balance ?: 0L), style = Brand.font(34, FontWeight.Bold), color = c.ink, maxLines = 1, modifier = Modifier.alignByBaseline())
                    Text("BTC", style = Brand.font(14, FontWeight.SemiBold, 1.5), color = c.brass, modifier = Modifier.alignByBaseline())
                }
                val fiat = BitcoinStore.fiat(v?.balance ?: 0L)
                Text("${Amount.sats(v?.balance ?: 0L)} sats" + (fiat?.let { "  ·  $it" } ?: ""), style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 2.dp))
                if ((v?.unconfirmed ?: 0L) != 0L) {
                    val u = v!!.unconfirmed
                    Text("${if (u > 0) "+" else "−"}${Amount.sats(kotlin.math.abs(u))} sats unconfirmed", style = Brand.small, color = c.brass, modifier = Modifier.padding(top = 4.dp))
                }
            }
            WalletStatus(w, ctx)
            ChipsRow(d, v, showLow, { showLow = !showLow }, showExposed, { showExposed = !showExposed })
            if (showLow && d?.addresses != null && v != null) LowPanel(d, v, batchProblem) { scanningBatch = true }
            if (showExposed && (v?.exposedCoins?.isNotEmpty() == true)) ExposedPanel(v) { ids ->
                move = MoveReq(ids, v!!.nextReceive); tab = 2; showExposed = false
            }
            val tabs = listOf("History" to R.drawable.btc_history, "Receive" to R.drawable.btc_receive, "Send" to R.drawable.btc_send, "Coins" to R.drawable.btc_coins)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                tabs.forEachIndexed { i, t -> Tab(t.first, t.second, active = tab == i, Modifier.weight(1f)) { if (i != tab) { move = null; bump = null }; tab = i } }
            }
            when (tab) {
                0 -> HistoryTab(w, d, v, ctx) { st -> bump = st; move = null; tab = 2 }
                1 -> ReceiveTab(d, v)
                2 -> when {
                    d?.isVault == true && d.vault != null -> VaultOpenFlow(w, d.vault!!, v) { tab = 0 }
                    d?.isVault == true -> VaultOpenPanel(w, v)
                    d != null && v != null -> BtcSend(w, d, v, move, bump) { move = null; bump = null; tab = 0 }
                    else -> Card { Text("Read the wallet from a server first, then you can build a payment.", style = Brand.body, color = c.grey) }
                }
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

/** The status lines (read chip, sync error, Live). Isolated so the fast-changing live/sync fields recompose only
 *  this small block, not the whole wallet page. */
@Composable
private fun WalletStatus(w: BitcoinWallet, ctx: android.content.Context) {
    val c = Brand.c
    SyncChip(w, ctx)
    if (!BitcoinStore.syncBusy) BitcoinStore.syncError?.let { Text(it, style = Brand.small, color = c.danger) }
    if (BitcoinStore.live) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(7.dp).clip(RoundedCornerShape(50)).background(c.good))
        Text("Live" + (BitcoinStore.liveNote?.let { " · $it" } ?: ""), style = Brand.small, color = c.good)
    }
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
private fun WalletInfoPage(w: BitcoinWallet) {
    val c = Brand.c
    val ctx = LocalContext.current
    val clip = LocalClipboardManager.current
    val d = w.parsed
    var name by remember(w.id) { mutableStateOf(w.name) }
    var sure by remember(w.id) { mutableStateOf(false) }
    BackHandler(enabled = true) { BitcoinStore.infoFor = null }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        TopBar(left = { BackButton("Back to wallet") { BitcoinStore.infoFor = null } })
        Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("Wallet details", style = Brand.headline, color = c.ink, modifier = Modifier.padding(top = 8.dp, bottom = 2.dp))
    // Name (editable, saved as you type)
    Card { Field("Name", name, { name = it; BitcoinStore.rename(w, it, ctx) }) }

    if (d != null) {
        // Multisig: the config to register on each KEY.
        if (d.isMultisig) {
            var registered by remember(w.id) { mutableStateOf(w.registered) }
            Card {
                SectionLabel("Register on each KEY")
                Spacer(Modifier.height(6.dp))
                Text("On the KEY: BITCOIN, Wallets, Import multisig, then scan this. Do it once on every KEY that signs for this wallet, and check the KEY shows ${d.threshold} of ${d.keys.size}.", style = Brand.small, color = c.grey)
                Spacer(Modifier.height(10.dp))
                AnimatedQr { n -> Exchange.multisigConfigEncoder(w.name, d, n) ?: io.favillakey.protocol.UREncoder("bytes", byteArrayOf(0x40)) }
                Spacer(Modifier.height(8.dp))
                if (registered) Text("Marked as registered on your KEYs.", style = Brand.small, color = c.good)
                else LinkText("My KEYs have registered it") { BitcoinStore.setRegistered(w, ctx); registered = true }
            }
        }
        val lock = d.vault
        if (lock != null) {
            // Vault: the deposit address and what the lock is.
            Card {
                SectionLabel("Quantum vault ${lock.index} · test")
                Spacer(Modifier.height(6.dp))
                Text(d.address(false, 0L) ?: "", style = Brand.font(15, FontWeight.SemiBold).copy(fontFamily = FontFamily.Monospace), color = c.ink)
                Spacer(Modifier.height(6.dp))
                Text("Lock ${lock.version} " + (if (lock.tagged) "(the lock with tags)" else "(the lock with pins)") + ", level ${lock.level}. The address is locked by hashes of ${lock.n} secret numbers the KEY makes from its words, not by a key. This phone holds the public lock only and cannot spend. One deposit, opened once. Not reviewed yet.", style = Brand.small, color = c.grey)
            }
            Card {
                SectionLabel("Public lock (for the proof)")
                Spacer(Modifier.height(6.dp))
                Text("It holds the top part of each of this vault's secrets: enough to search, not to spend. Share it only after the vault is spent.", style = Brand.small, color = c.grey)
                Spacer(Modifier.height(8.dp))
                SmallButton("Copy the public lock") {
                    val ur = io.favillakey.protocol.UREncoder("bytes", io.favillakey.protocol.URCBOR.Bytes(lock.serialized).encoded()).nextPart().uppercase()
                    clip.setText(AnnotatedString(ur))
                }
            }
        } else {
            // Signer(s): fingerprint and path. An address-only wallet has no key object, so show its fingerprint and the single-sig path.
            Card {
                SectionLabel(if (d.isMultisig) "Signers" else "Signer")
                Spacer(Modifier.height(6.dp))
                if (d.keys.isEmpty() && d.isAddressOnly) Text("${d.fingerprint.hex()} · m/84h/0h/0h", style = Brand.font(15, FontWeight.SemiBold), color = c.ink)
                else d.keys.forEach { k -> Text("${k.fingerprint.hex()} · m/${BIP32Path.text(k.path)}", style = Brand.font(15, FontWeight.SemiBold), color = c.ink, modifier = Modifier.padding(vertical = 2.dp)) }
            }
            val set = d.addresses
            if (set != null) {
                // Address-only wallet: show the counts and what it is, not the raw lines.
                Card {
                    SectionLabel("Addresses on this phone")
                    Spacer(Modifier.height(6.dp))
                    Text("${set.receive.size} receive · ${set.change.size} change", style = Brand.font(16, FontWeight.SemiBold), color = c.ink)
                    Spacer(Modifier.height(6.dp))
                    Text("Single sig (private): an address-only wallet. The KEY sent these addresses and no key: this phone holds no xpub, and learns an address's public key only when a coin is spent from it. It cannot work out any other address. Fetch more from the KEY when they run low.", style = Brand.small, color = c.grey)
                }
            } else {
                // xpub single-sig or multisig: the readable descriptor.
                Card {
                    SectionLabel("Descriptor")
                    Spacer(Modifier.height(6.dp))
                    Text(w.descriptor, style = Brand.font(12).copy(fontFamily = FontFamily.Monospace), color = c.grey)
                    Spacer(Modifier.height(10.dp))
                    SmallButton("Copy") { clip.setText(AnnotatedString(w.descriptor)) }
                    Spacer(Modifier.height(8.dp))
                    Text("Public keys only: it shows this wallet's balance to whoever has it, and cannot spend. It opens the same wallet in Sparrow.", style = Brand.small, color = c.grey)
                    if (!d.isMultisig) Text("This is the wallet's full key (xpub): it shows this phone, and anyone who gets a copy, every address and public key the wallet will ever have. A Single sig (private) wallet holds none of that.", style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 6.dp))
                }
            }
        }
    }

            // Remove (two taps).
            Text(
                if (sure) "Tap again to remove it from this phone" else "Remove this wallet",
                style = Brand.font(15, FontWeight.SemiBold), color = c.danger,
                modifier = Modifier.clickable { if (sure) { BitcoinStore.infoFor = null; BitcoinStore.open = null; BitcoinStore.remove(w, ctx); BitcoinLive.restart(ctx) } else sure = true },
            )
            Text("Removing it here forgets the watch-only copy. The bitcoin stays where it is, under the keys on your KEY.", style = Brand.small, color = c.grey)
            Spacer(Modifier.height(16.dp))
        }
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
private fun LowPanel(d: Descriptor, v: WalletView, problem: String?, onScan: () -> Unit) {
    val c = Brand.c
    val set = d.addresses ?: return
    val k = set.nextBatch
    Card {
        SectionLabel("Addresses")
        Spacer(Modifier.height(6.dp))
        Text("This wallet holds the addresses the KEY has sent, not the key that makes them. When it runs low, scan the next batch from the KEY.", style = Brand.body, color = c.grey)
        Spacer(Modifier.height(8.dp))
        Text("On the KEY: BITCOIN, Wallets, Single-sig, Send addresses, then batch ${k * 100} to ${k * 100 + 99}. It merges with this wallet.", style = Brand.small, color = c.grey)
        problem?.let { Spacer(Modifier.height(8.dp)); Text(it, style = Brand.small, color = c.danger) }
        Spacer(Modifier.height(12.dp))
        BrandButton("SCAN THE NEXT BATCH") { onScan() }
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
    if (d?.isVault == true) { VaultReceive(d, v); return }
    var showingAll by remember { mutableStateOf(false) }
    var shownIndex by remember { mutableStateOf<Long?>(null) }
    val index = if (d?.isVault == true) 0L else (shownIndex ?: v?.nextReceive ?: 0L)
    val address = d?.address(false, index)
    if (address == null && !showingAll) {
        Card { Text("No receive address available. For an address-only wallet, fetch a batch of addresses from the KEY first.", style = Brand.body, color = c.grey) }
        return
    }
    if (showingAll && d != null && v != null) {
        AddressBrowser(d, v, onPickReceive = { i -> shownIndex = i; showingAll = false }, onClose = { showingAll = false })
        return
    }
    SectionLabel("Receive")
    if (address != null) QrImage(address, Modifier.padding(horizontal = 24.dp))
    Card {
        Text(if (d?.isVault == true) "The vault's one deposit address" else "Address ${index + 1}", style = Brand.small, color = c.grey)
        Spacer(Modifier.height(6.dp))
        Text(address ?: "", style = Brand.font(14).copy(fontFamily = FontFamily.Monospace), color = c.ink)
        if (v != null && d?.isVault != true && v.isSpentFrom(false, index))
            Text("This address has been used and spent from. Use a fresh one.", style = Brand.small, color = c.danger, modifier = Modifier.padding(top = 6.dp))
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            address?.let { addr -> SmallButton("Copy address") { clip.setText(AnnotatedString(addr)) } }
            if (d?.isVault != true) LinkText("All addresses") { showingAll = true }
        }
        if (d?.isVault == true) {
            Spacer(Modifier.height(10.dp))
            Text("Pay this address once. A quantum vault is opened a single time.", style = Brand.small, color = c.brass)
        }
    }
}

@Composable
private fun VaultReceive(d: Descriptor, v: WalletView?) {
    val c = Brand.c
    val clip = LocalClipboardManager.current
    val address = d.address(false, 0L)
    // Show the one deposit address only until a payment is seen; a vault takes a single deposit.
    val paid = (v?.rows?.isNotEmpty() == true)
    SectionLabel("Receive")
    if (!paid && address != null) {
        QrImage(address, Modifier.padding(horizontal = 24.dp))
        Card {
            Text("The vault's one deposit address", style = Brand.small, color = c.grey)
            Spacer(Modifier.height(6.dp))
            Text(address, style = Brand.font(14).copy(fontFamily = FontFamily.Monospace), color = c.ink)
            Spacer(Modifier.height(12.dp))
            SmallButton("Copy address") { clip.setText(AnnotatedString(address)) }
            Spacer(Modifier.height(10.dp))
            Text("Pay this address once. A quantum vault is opened a single time.", style = Brand.small, color = c.brass)
        }
    } else {
        Card {
            Text("This vault has taken its deposit", style = Brand.font(15, FontWeight.SemiBold), color = c.ink)
            Spacer(Modifier.height(6.dp))
            Text("A quantum vault opens once. Its deposit address is not shown again.", style = Brand.small, color = c.grey)
            if ((v?.rows?.size ?: 0) > 1) {
                Spacer(Modifier.height(8.dp))
                Text("More than one payment has been seen at this vault. Only the first deposit is what the vault opens.", style = Brand.small, color = c.danger)
            }
        }
    }
}

@Composable
private fun VaultOpenPanel(w: BitcoinWallet, v: WalletView?) {
    val c = Brand.c
    val state = vaultState(w, v)
    SectionLabel("Open the vault")
    Card {
        state?.let {
            VaultPill(it); Spacer(Modifier.height(8.dp))
            Text(vStateLine(it), style = Brand.font(15, FontWeight.SemiBold), color = if (it == VState.Open) c.danger else c.ink)
            Spacer(Modifier.height(8.dp))
        }
        Text("A quantum vault is opened by searching for a version of the payment the vault's secrets line up with, then having the KEY prove the openings. On Android that search, and the opening flow, are the next piece of work. For now, open this vault from the iPhone app; this phone watches its state and holds its deposit.", style = Brand.small, color = c.grey)
    }
}

private fun batchLabel(k: Long): String = "${k * AddressSet.RECEIVE_PER_BATCH} to ${k * AddressSet.RECEIVE_PER_BATCH + AddressSet.RECEIVE_PER_BATCH - 1}"

@Composable
private fun AddressBrowser(d: Descriptor, v: WalletView, onPickReceive: (Long) -> Unit, onClose: () -> Unit) {
    val c = Brand.c
    val clip = LocalClipboardManager.current
    var change by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var shown by remember { mutableStateOf(30) }
    val next = if (change) v.nextChange else v.nextReceive
    val wanted: Long? = query.trim().toLongOrNull()?.let { it - 1 }?.takeIf { it in 0..2_147_483_647L }

    Row(verticalAlignment = Alignment.CenterVertically) {
        SectionLabel("All addresses"); Spacer(Modifier.weight(1f)); LinkText("Close") { onClose() }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
        Tab("Receive", R.drawable.btc_receive, active = !change, Modifier.weight(1f)) { change = false; query = "" }
        Tab("Change", R.drawable.btc_coins, active = change, Modifier.weight(1f)) { change = true; query = "" }
    }
    Field("Go to address number", query, { query = it.filter { ch -> ch.isDigit() } }, hint = "101010")
    if (query.isNotEmpty() && wanted == null) Text("Type a number from 1 to 2147483647.", style = Brand.small, color = c.danger)

    Card(padding = 0.dp) {
        if (wanted != null) {
            AddrRow(d, v, change, wanted, next, clip, onPickReceive)
            if (!d.isAddressOnly && wanted >= next + WalletSync.GAP)
                Text("Address ${wanted + 1} is more than ${WalletSync.GAP} past the last one used. The wallet only looks ${WalletSync.GAP} ahead, so a payment there will not show until the addresses before it are used.", style = Brand.small, color = c.danger, modifier = Modifier.padding(16.dp))
        } else {
            val cap = if (d.isAddressOnly) (if (change) d.addresses?.unused(true, 0L)?.toLong() ?: 0L else d.addresses?.unused(false, 0L)?.toLong() ?: 0L) else Long.MAX_VALUE
            val listed = minOf(shown.toLong(), maxOf(cap, next + 1))
            var n = 0L
            while (n < listed) {
                if (n > 0L) Hairline()
                AddrRow(d, v, change, n, next, clip, onPickReceive)
                n++
            }
        }
    }
    if (wanted == null) {
        val cap = if (d.isAddressOnly) (if (change) d.addresses?.unused(true, 0L)?.toLong() ?: 0L else d.addresses?.unused(false, 0L)?.toLong() ?: 0L) else Long.MAX_VALUE
        if (shown.toLong() < maxOf(cap, next + 1)) LinkText("Show 30 more") { shown += 30 }
        else if (d.isAddressOnly) Text("That is every ${if (change) "change" else "receive"} address this phone holds. The KEY has the rest: Send addresses, on the KEY.", style = Brand.small, color = c.grey)
    }
    Text(if (change) "Change addresses are where the rest of a spent coin comes back to. They are listed to check against the KEY or another wallet."
         else "Tap a receive address to show its QR. Every one belongs to this wallet and the KEY can spend from any of them.", style = Brand.small, color = c.grey)
}

@Composable
private fun AddrRow(d: Descriptor, v: WalletView, change: Boolean, i: Long, next: Long, clip: androidx.compose.ui.platform.ClipboardManager, onPickReceive: (Long) -> Unit) {
    val c = Brand.c
    val addr = d.address(change, i) ?: ""
    val held = v.coins.filter { it.change == change && it.index == i }.sumOf { it.value }
    val used = i < next
    val spentFrom = v.isSpentFrom(change, i)
    Row(
        Modifier.fillMaxWidth().clickable(enabled = addr.isNotEmpty()) { if (!change) onPickReceive(i) else clip.setText(AnnotatedString(addr)) }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("${i + 1}", style = Brand.font(15, FontWeight.Bold).copy(fontFamily = FontFamily.Monospace), color = c.brass, modifier = Modifier.widthIn(min = 34.dp))
        Column(Modifier.weight(1f)) {
            Text(if (addr.isEmpty()) "Not on this phone: the KEY has it" else addr, style = Brand.font(13, FontWeight.SemiBold), color = if (addr.isEmpty()) c.grey else c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val status = when {
                addr.isEmpty() -> "On the KEY, Send addresses: " + batchLabel(i / AddressSet.RECEIVE_PER_BATCH)
                held > 0 -> "${Amount.btc(held)} BTC here"
                used -> "Used before, empty now"
                i == next -> "Next unused"
                else -> "Unused"
            }
            Text(status, style = Brand.small, color = if (held > 0) c.good else if (i == next) c.brass else c.grey)
            if (spentFrom) Text(if (held > 0) "Spent from before: its public key is exposed" else "Spent from: do not reuse", style = Brand.small, color = c.danger)
        }
        if (addr.isNotEmpty()) Icon(if (change) Glyph.Chevron else Glyph.Down, c.grey, 16.dp)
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
private fun Tab(title: String, icon: Int, active: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val c = Brand.c
    val fg = if (active) c.onBrass else c.grey
    Column(
        modifier.clip(RoundedCornerShape(12.dp)).background(if (active) c.brassFill else c.card)
            .then(if (active) Modifier else Modifier.border(1.dp, c.line, RoundedCornerShape(12.dp)))
            .clickable(onClick = onClick).padding(vertical = 9.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        androidx.compose.material3.Icon(androidx.compose.ui.res.painterResource(icon), contentDescription = null, tint = fg, modifier = Modifier.size(19.dp))
        Text(title, style = Brand.font(11, FontWeight.SemiBold), color = fg, maxLines = 1)
    }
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
    var showPaste by remember { mutableStateOf(false) }
    var building by remember { mutableStateOf(false) }           // the multisig builder is on screen
    var scanCosigner by remember { mutableStateOf(false) }
    var scanImport by remember { mutableStateOf(false) }          // "Made elsewhere": a descriptor or config QR
    var cosigners by remember { mutableStateOf(listOf<DescriptorKey>()) }
    var threshold by remember { mutableStateOf(2) }
    var name by remember { mutableStateOf("") }                   // the multisig wallet's name

    fun opened(w: BitcoinWallet) { BitcoinStore.adding = false; BitcoinStore.open = w; BitcoinLive.restart(ctx) }

    // "Made elsewhere": a wallet scanned from Sparrow or another app (a descriptor, a multisig config, or a vault lock).
    fun fromText(t: String): Boolean {
        val d = Descriptor.parse(t)
        val cfg = if (d == null) Exchange.descriptorFromMultisigConfig(t) else null
        return when {
            d != null -> { opened(BitcoinStore.add("", d, ctx)); true }
            cfg != null -> { opened(BitcoinStore.add(cfg.first, cfg.second, ctx)); true }
            else -> false
        }
    }
    fun gotImport(s: Scanned) {
        scanImport = false
        val raw = urBytes(s)
        val lock = if (raw != null && raw.size >= 4 && String(raw.copyOfRange(0, 4), Charsets.US_ASCII) == "FVPL")
            runCatching { VaultLock.read(raw, VaultLock.keyLevels + VaultLock.keyLevelsV2) }.getOrNull() else null
        when {
            lock != null -> opened(BitcoinStore.addVault(lock, ctx))
            s is Scanned.Text && fromText(s.text.trim()) -> {}
            else -> problem = "That code isn't a wallet this app reads. It takes a descriptor, a multisig config, or a vault's lock."
        }
    }

    fun gotCosigner(s: Scanned) {
        scanCosigner = false
        val k = offered(s).firstOrNull { it.multisig }
        if (k == null) { problem = "That code has no cosigner key in it. On the KEY: BITCOIN, Wallets, Export cosigner key."; return }
        if (cosigners.any { it.key.publicKey.contentEquals(k.key.key.publicKey) }) { problem = "That signer is already in the list."; return }
        problem = null
        cosigners = cosigners + k.key
        threshold = minOf(maxOf(threshold, 1), cosigners.size)
    }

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

    if (scanCosigner) {
        BtcScanner(prompt = "On the KEY: BITCOIN, Wallets, Export cosigner key. Scan its code.", onCancel = { scanCosigner = false }, onResult = { gotCosigner(it) })
        return
    }
    if (scanImport) {
        BtcScanner(prompt = "Scan a wallet's descriptor, or the multisig file another wallet app shows as a QR code.", onCancel = { scanImport = false }, onResult = { gotImport(it) })
        return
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
    if (building) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            TopBar(left = { BackButton("Back") { building = false; problem = null } })
            Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("Multisig: scan each KEY", style = Brand.headline, color = c.ink, modifier = Modifier.padding(top = 8.dp, bottom = 2.dp))
                problem?.let { Card { Text(it, style = Brand.body, color = c.danger) } }
                Field("Name", name, { name = it }, hint = "Family vault")
                Card {
                    SectionLabel("Signers")
                    Spacer(Modifier.height(6.dp))
                    if (cosigners.isEmpty()) Text("None yet. Add each signer's cosigner key, 2 to 7 of them: KEYs, or other signing devices. Each one shows its cosigner key.", style = Brand.small, color = c.grey)
                    cosigners.forEachIndexed { i, k ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("Signer ${i + 1}  ·  ${k.fingerprint.hex()}", style = Brand.font(14, FontWeight.SemiBold), color = c.ink)
                                Text(k.text, style = Brand.font(11).copy(fontFamily = FontFamily.Monospace), color = c.grey, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            LinkText("Remove") { cosigners = cosigners.filterIndexed { j, _ -> j != i }; threshold = minOf(threshold, maxOf(1, cosigners.size)) }
                        }
                    }
                    if (cosigners.size < 7) { Spacer(Modifier.height(8.dp)); LinkText("Scan a signer's key") { problem = null; scanCosigner = true } }
                }
                if (cosigners.size >= 2) Card {
                    SectionLabel("Signatures needed to spend")
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        RoundButton(label = "Fewer", onClick = { threshold = maxOf(1, threshold - 1) }) { Text("−", style = Brand.font(20, FontWeight.Bold), color = c.brass) }
                        Text("${minOf(threshold, cosigners.size)} of ${cosigners.size}", style = Brand.font(18, FontWeight.Bold), color = c.ink)
                        RoundButton(label = "More", onClick = { threshold = minOf(cosigners.size, threshold + 1) }) { Text("+", style = Brand.font(20, FontWeight.Bold), color = c.brass) }
                    }
                }
                BrandButton("CREATE THE WALLET", enabled = cosigners.size >= 2) {
                    val d = Descriptor.multisig(minOf(threshold, cosigners.size), cosigners)
                    opened(BitcoinStore.add(name.trim(), d, ctx))
                }
                Text("After this the wallet is shown as a QR code (Wallet details) for each KEY to register: BITCOIN, Wallets, Import multisig. A KEY signs only for a multisig wallet it has registered.", style = Brand.small, color = c.grey)
                Spacer(Modifier.height(16.dp))
            }
        }
        return
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        TopBar(left = { BackButton("Back") { BitcoinStore.adding = false } })
        Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("Add a wallet", style = Brand.headline, color = c.ink, modifier = Modifier.padding(top = 8.dp, bottom = 2.dp))
            problem?.let { Card { Text(it, style = Brand.body, color = c.danger) } }
            AddRow(R.drawable.btc_key_shield, "Single sig (private)", "Your KEY sends addresses, never a key. Quantum hygiene: no public key leaves the KEY until a coin is spent.", tag = "RECOMMENDED") { problem = null; scanning = AddKind.Private }
            AddRow(R.drawable.btc_key, "Single sig (xpub)", "Your KEY sends its full account key. Shows every address. What Sparrow uses.") { problem = null; scanning = AddKind.Xpub }
            AddRow(R.drawable.btc_key_ring, "Multisig", "Several signers, any m of n to spend.") { problem = null; building = true }
            AddRow(R.drawable.btc_vault, "Quantum vault", "An address locked by hashes, not by a key. One deposit, opened once. Not reviewed yet: small amounts only.", tag = "TEST") { problem = null; scanning = AddKind.Vault }
            AddRow(R.drawable.btc_import, "Made elsewhere", "Scan a wallet from Sparrow or another app.") { problem = null; scanImport = true }
            AddRow(R.drawable.btc_paste, "Paste a descriptor", "wpkh(...) or wsh(sortedmulti(...)), or a vault's UR:BYTES lines.") { showPaste = !showPaste }
            if (showPaste) Card {
                PasteField(paste) { paste = it }
                Spacer(Modifier.height(12.dp))
                SmallButton("Add from text") {
                    problem = null
                    if (!fromText(paste.trim())) problem = "That isn't a descriptor or a multisig config this app can read."
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun AddRow(icon: Int, title: String, sub: String, tag: String? = null, onClick: () -> Unit) {
    val c = Brand.c
    Card(padding = 0.dp) {
        Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Box(Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(c.bg).border(1.dp, c.line, RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
                androidx.compose.material3.Icon(androidx.compose.ui.res.painterResource(icon), contentDescription = null, tint = c.brass, modifier = Modifier.size(24.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(title, style = Brand.font(17, FontWeight.Bold), color = c.ink)
                Text(sub, style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 2.dp))
                if (tag != null) Text(tag, style = Brand.font(11, FontWeight.Bold, 1.2), color = c.brass, modifier = Modifier.padding(top = 4.dp))
            }
            Icon(Glyph.Chevron, c.grey, 18.dp)
        }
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
