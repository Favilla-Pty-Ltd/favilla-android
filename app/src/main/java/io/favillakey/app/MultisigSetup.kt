// MultisigSetup.kt - the guided multisig setup, five steps (the owner's design,
// 26 Dec 2026; firmware issue #164, section 2, with the pages of section 4).
// = App/Bitcoin/MultisigSetup.swift in the iPhone app.
//
//   1 How many KEYs?         2 of 3, 2 of 2, 3 of 5, or other numbers; the name
//   2 Scan each KEY          each KEY shows its key (1 Share this KEY); one row a KEY
//   3 Show it to each KEY    the wallet's code for each KEY to add (2 Add the wallet)
//   4 Test it                address 0 as a code; each KEY should say It matches (3 Check it)
//   5 Keep a copy            the wallet file, which a multisig needs as well as seed words
//
// No "cosigner", "descriptor", "config" or "policy" on these pages. The wallet exists
// only after step 2 is complete. Progress is kept (MultisigDraft): a setup left half
// way opens again at its step with the KEYs already scanned. The app cannot know a KEY
// has added the wallet, so step 3 is ticked by hand, KEY by KEY.
package io.favillakey.app

import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import io.favillakey.protocol.Descriptor
import io.favillakey.protocol.DescriptorKey
import io.favillakey.protocol.Exchange
import io.favillakey.protocol.KeyMenu
import io.favillakey.protocol.UREncoder
import io.favillakey.protocol.hex

data class MultisigDraft(
    val step: Int = 1,
    val m: Int = 2,
    val n: Int = 3,
    val name: String = "",
    val keys: List<String> = emptyList(),     // each KEY's key as text (DescriptorKey.text), in the order scanned
    val names: List<String> = emptyList(),    // one a KEY: "Home KEY", "KEY 2"...
    val wallet: String? = null,               // the wallet's id, made when step 2 is complete
    val shown: Int = 0,                       // step 3: how many KEYs the owner says have added it
) {
    fun keyName(i: Int): String = names.getOrNull(i)?.takeIf { it.isNotEmpty() } ?: defaultName(i)
    val parsedKeys: List<DescriptorKey> get() = keys.mapNotNull { DescriptorKey.parse(it) }
    val descriptor: Descriptor? get() {
        val k = parsedKeys
        return if (k.size == n && k.size >= 2 && m in 1..n) Descriptor.multisig(m, k) else null
    }

    private fun json(): String = org.json.JSONObject()
        .put("step", step).put("m", m).put("n", n).put("name", name)
        .put("keys", org.json.JSONArray(keys)).put("names", org.json.JSONArray(names))
        .put("wallet", wallet ?: "").put("shown", shown).toString()

    fun save(ctx: Context) {
        if (Demo.mode != null) return
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(STORE, json()).apply()
    }

    companion object {
        private const val PREFS = "favilla_btc"
        private const val STORE = "multisigDraft"
        /** The KEY keeps 23 characters of the name. */
        const val NAME_LIMIT = 23

        fun defaultName(i: Int): String = if (i == 0) "Home KEY" else "KEY ${i + 1}"

        fun load(ctx: Context): MultisigDraft? {
            sample()?.let { return it }
            if (Demo.mode != null) return null
            val js = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(STORE, null) ?: return null
            return runCatching {
                val o = org.json.JSONObject(js)
                fun list(k: String): List<String> { val a = o.getJSONArray(k); return (0 until a.length()).map { a.getString(it) } }
                MultisigDraft(o.getInt("step"), o.getInt("m"), o.getInt("n"), o.getString("name"), list("keys"), list("names"),
                    o.optString("wallet").takeIf { it.isNotEmpty() }, o.optInt("shown"))
            }.getOrNull()
        }

        fun clear(ctx: Context) { if (Demo.mode == null) ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(STORE).apply() }

        /** A wallet whose setup was not finished (not added on its KEYs, or not tested): the draft to carry on
         *  from. The kept one if it is this wallet's, else one made from the wallet itself. */
        fun resume(w: BitcoinWallet, ctx: Context): MultisigDraft? {
            load(ctx)?.takeIf { it.wallet == w.id }?.let { return it }
            val d = w.parsed?.takeIf { it.isMultisig } ?: return null
            return MultisigDraft(
                step = if (w.registered) 4 else 3, m = d.threshold, n = d.keys.size, name = w.name,
                keys = d.keys.map { it.text }, names = d.keys.indices.map { defaultName(it) }, wallet = w.id,
                shown = if (w.registered) d.keys.size else 0,
            )
        }

        /** The sample runs' drafts: the pictures' own state (Home KEY added, KEY 2 next). */
        fun sample(): MultisigDraft? {
            val mode = Demo.mode ?: return null
            if (!mode.startsWith("btc-multisig") || mode == "btc-multisig-untested") return null
            val all = BitcoinStore.multisigKeys
            val names = listOf(defaultName(0), defaultName(1), defaultName(2))
            val wallet = BitcoinStore.wallets.firstOrNull { it.parsed?.isMultisig == true }?.id
            return when (mode) {
                "btc-multisig-1" -> MultisigDraft(1, name = "My multisig", names = names)
                "btc-multisig" -> MultisigDraft(2, name = "My multisig", keys = all.take(1), names = names)
                "btc-multisig-add" -> MultisigDraft(3, name = "My multisig", keys = all, names = names, wallet = wallet)
                "btc-multisig-test" -> MultisigDraft(4, name = "My multisig", keys = all, names = names, wallet = wallet, shown = 3)
                else -> MultisigDraft(5, name = "My multisig", keys = all, names = names, wallet = wallet, shown = 3)
            }
        }
    }
}

/** [onDone]: the setup is finished (the wallet), or left (null). Progress is kept either way. */
@Composable
fun MultisigSetup(start: MultisigDraft? = null, onDone: (BitcoinWallet?) -> Unit) {
    val c = Brand.c
    val ctx = LocalContext.current
    var draft by remember {
        var d = start ?: MultisigDraft.load(ctx) ?: MultisigDraft()
        // A kept draft whose wallet has since been removed starts again.
        if (d.wallet != null && BitcoinStore.wallets.none { it.id == d.wallet }) d = MultisigDraft()
        mutableStateOf(d)
    }
    fun set(d: MultisigDraft) { draft = d; d.save(ctx) }
    var scanning by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    var showing by remember { mutableStateOf<BtcInfo?>(null) }
    var renaming by remember { mutableStateOf<Int?>(null) }
    var other by remember { mutableStateOf(false) }

    val wallet = draft.wallet?.let { id -> BitcoinStore.wallets.firstOrNull { it.id == id } }
    val next = draft.keys.size
    val scannedAll = draft.keys.size >= draft.n

    fun back() { problem = null; if (draft.step > 1) set(draft.copy(step = draft.step - 1)) else onDone(null) }
    BackHandler(enabled = true) { back() }

    fun gotKey(s: Scanned) {
        scanning = false
        val offered = when (s) { is Scanned.Text -> Exchange.keys(s.text); is Scanned.Ur -> Exchange.keys(s.type, s.cbor) }
        val k = offered.firstOrNull { it.multisig }
        if (k == null) { problem = "That code has no multisig key in it. Try again."; return }
        if (draft.parsedKeys.any { it.key.publicKey.contentEquals(k.key.key.publicKey) }) { problem = "That KEY is already added. Scan the next one."; return }
        problem = null
        val keys = draft.keys + k.key.text
        set(draft.copy(keys = keys, names = (0 until maxOf(keys.size, draft.names.size)).map { draft.keyName(it) }))
    }

    if (scanning) {
        BtcScanner(onCancel = { scanning = false }, title = "Scan " + draft.keyName(next), route = KeyMenu.Route.MultiShare,
            info = BtcInfo.Multi, bar = 2 to 5, onResult = { gotKey(it) })
        return
    }

    val title = when (draft.step) {
        1 -> "How many KEYs?"; 2 -> "Scan each KEY"; 3 -> "Show it to each KEY"; 4 -> "Test it before you use it"; else -> "Keep a copy of the wallet"
    }
    Column(Modifier.fillMaxSize().background(c.bg)) {
        TopBar(left = { BackRound("Back") { back() } }, right = { InfoButton("About multisig") { showing = BtcInfo.Multi } })
        Column(Modifier.fillMaxSize().padding(start = 20.dp, end = 20.dp, bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            StepBar(5, draft.step)
            Text(title, style = Simple.title, color = c.ink)
            problem?.let { Text(it, style = Brand.small, color = c.danger) }
            when (draft.step) {
                // ---- 1 How many KEYs?
                1 -> {
                    Text("You choose how many must agree before any bitcoin moves.", style = Brand.font(15), color = c.grey)
                    val preset = if (other) 3 else if (draft.m == 2 && draft.n == 3) 0 else if (draft.m == 2 && draft.n == 2) 1 else if (draft.m == 3 && draft.n == 5) 2 else 3
                    val locked = draft.wallet != null
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Choice("2 of 3", "Best for most people. Lose one KEY and you can still spend.", preset == 0, !locked) { other = false; set(draft.copy(m = 2, n = 3)) }
                        Choice("2 of 2", "Two people, both agree. Lose either one and its words, and the money is stuck.", preset == 1, !locked) { other = false; set(draft.copy(m = 2, n = 2)) }
                        Choice("3 of 5", "A family or a business. Two can go missing.", preset == 2, !locked) { other = false; set(draft.copy(m = 3, n = 5)) }
                        Choice("Other", "Pick your own numbers. Up to 7 KEYs.", preset == 3, !locked) { other = true }
                        if (preset == 3) {
                            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.card).padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Stepper("${draft.n} KEYs", { if (draft.n > 2) set(draft.copy(n = draft.n - 1, m = minOf(draft.m, draft.n - 1))) }, { if (draft.n < 7) set(draft.copy(n = draft.n + 1)) })
                                Stepper("${draft.m} must agree", { if (draft.m > 1) set(draft.copy(m = draft.m - 1)) }, { if (draft.m < draft.n) set(draft.copy(m = draft.m + 1)) })
                            }
                        }
                        val shape = RoundedCornerShape(16.dp)
                        Box(Modifier.fillMaxWidth().clip(shape).background(c.card).border(1.dp, c.line, shape).heightIn(min = 52.dp).padding(horizontal = 16.dp), contentAlignment = Alignment.CenterStart) {
                            if (draft.name.isEmpty()) Text("Name the wallet", style = Brand.font(17), color = c.faint)
                            BasicTextField(draft.name, { set(draft.copy(name = it.take(MultisigDraft.NAME_LIMIT))) }, singleLine = true,
                                textStyle = Brand.font(17).copy(color = c.ink), cursorBrush = SolidColor(c.brass), modifier = Modifier.fillMaxWidth())
                        }
                    }
                    BrandButton("NEXT") {
                        // Fewer KEYs than were scanned: the extra ones are dropped, never the wallet made.
                        set(draft.copy(step = 2, keys = draft.keys.take(draft.n)))
                    }
                }
                // ---- 2 Scan each KEY
                2 -> {
                    OnYourKey(KeyMenu.Route.MultiShare)
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        for (i in 0 until draft.n) {
                            val added = i < draft.keys.size
                            val isNext = i == next && !scannedAll
                            val code = draft.parsedKeys.getOrNull(i)?.fingerprint?.hex()?.uppercase()?.let { it.take(4) + " " + it.drop(4) } ?: ""
                            val shape = RoundedCornerShape(14.dp)
                            Row(
                                Modifier.fillMaxWidth().clip(shape).background(c.card).border(if (isNext) 1.5.dp else 1.dp, if (isNext) c.brass else c.line, shape)
                                    .heightIn(min = 48.dp).clickable { renaming = i }.padding(horizontal = 16.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                MenuIcon("key", c.brass, 24.dp)
                                Text(
                                    buildAnnotatedString {
                                        withStyle(SpanStyle(color = c.ink, fontWeight = FontWeight.SemiBold)) { append(draft.keyName(i)) }
                                        if (added) withStyle(SpanStyle(color = c.grey, fontSize = Brand.small.fontSize)) { append("  $code") }
                                    },
                                    style = Brand.font(16), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                                )
                                Text(if (added) "Added" else if (isNext) "Next" else "Not yet", style = Brand.font(14, FontWeight.SemiBold), color = if (added) c.good else if (isNext) c.brass else c.grey)
                            }
                        }
                    }
                    if (scannedAll) BrandButton("NEXT") {
                        if (draft.wallet == null) {
                            val d = draft.descriptor
                            if (d == null) { problem = "Those keys do not make a wallet. Scan each KEY again." }
                            else {
                                val w = BitcoinStore.add(draft.name.trim(), d, ctx)
                                if (!w.registered) BitcoinStore.setTested(w, false, ctx)
                                BitcoinLive.restart(ctx)
                                problem = null; set(draft.copy(wallet = w.id, step = 3))
                            }
                        } else { problem = null; set(draft.copy(step = 3)) }
                    } else BrandButton("SCAN " + draft.keyName(next).uppercase()) { problem = null; scanning = true }
                }
                // ---- 3 Show it to each KEY
                3 -> {
                    OnYourKey(KeyMenu.Route.MultiAdd)
                    val d = wallet?.parsed
                    if (wallet != null && d != null) {
                        Box(Modifier.fillMaxWidth().weight(1f).padding(horizontal = 30.dp), contentAlignment = Alignment.TopCenter) {
                            AnimatedQr(bare = true) { n -> Exchange.multisigConfigEncoder(wallet.name, d, n) ?: UREncoder("bytes", byteArrayOf(0x40)) }
                        }
                        val i = minOf(draft.shown, draft.n - 1)
                        BrandButton(draft.keyName(i).uppercase() + " HAS IT") {
                            val shown = minOf(draft.n, draft.shown + 1)
                            if (shown >= draft.n) { BitcoinStore.setRegistered(wallet, ctx); set(draft.copy(shown = shown, step = 4)) } else set(draft.copy(shown = shown))
                        }
                    } else { Text("This wallet is gone.", style = Brand.body, color = c.grey); Spacer(Modifier.weight(1f)) }
                }
                // ---- 4 Test it before you use it
                4 -> {
                    OnYourKey(KeyMenu.Route.MultiCheck)
                    val addr = wallet?.parsed?.address(false, 0L)
                    if (wallet != null && addr != null) {
                        Column(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                            QrImage("bitcoin:" + addr.uppercase(), Modifier.padding(horizontal = 44.dp))
                            // In plain view, never only behind an (i): stop if it does not match.
                            Text("If a KEY does not say It matches, stop. Do not send bitcoin here.", style = Brand.font(15, FontWeight.SemiBold), color = c.danger,
                                textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
                        }
                        BrandButton("IT MATCHES") { BitcoinStore.setTested(wallet, true, ctx); set(draft.copy(step = 5)) }
                    } else { Text("This wallet is gone.", style = Brand.body, color = c.grey); Spacer(Modifier.weight(1f)) }
                }
                // ---- 5 Keep a copy of the wallet
                else -> {
                    // In plain view: a multisig needs its wallet file as well as seed words.
                    Text("Seed words alone may not be enough to get a multisig back. If a KEY is lost, you need this file as well as the other words.", style = Brand.font(16), color = c.ink)
                    Text("Keep one copy with each set of seed words. It can't spend, but it shows your balance.", style = Brand.font(15), color = c.grey)
                    Spacer(Modifier.weight(1f))
                    BrandButton("SAVE THE WALLET FILE") {
                        val d = wallet?.parsed
                        val text = if (wallet != null && d != null) Exchange.multisigConfig(wallet.name, d) else null
                        if (text == null) problem = "The wallet file could not be made."
                        else {
                            problem = null
                            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text).putExtra(Intent.EXTRA_SUBJECT, wallet!!.name + " wallet file")
                            ctx.startActivity(Intent.createChooser(send, "Save the wallet file"))
                        }
                    }
                    BrandButton("DONE", filled = false) { MultisigDraft.clear(ctx); onDone(wallet) }
                }
            }
        }
    }
    showing?.let { InfoSheet(it) { showing = null } }
    renaming?.let { i -> RenameKey(draft.keyName(i), onClose = { renaming = null }) { name ->
        val names = (0 until maxOf(draft.n, draft.names.size)).map { draft.keyName(it) }.toMutableList()
        names[i] = name.trim().take(16).ifEmpty { MultisigDraft.defaultName(i) }
        set(draft.copy(names = names)); renaming = null
    } }
}

@Composable
private fun Choice(head: String, text: String, on: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val c = Brand.c
    val shape = RoundedCornerShape(16.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(c.card).border(if (on) 1.5.dp else 1.dp, if (on) c.brass else c.line, shape)
            .clickable(enabled = enabled, onClick = onClick).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(head, style = Brand.font(17, FontWeight.SemiBold), color = c.ink)
        Text(text, style = Brand.font(14), color = c.grey)
    }
}

@Composable
private fun Stepper(label: String, less: () -> Unit, more: () -> Unit) {
    val c = Brand.c
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = Brand.font(16, FontWeight.SemiBold), color = c.ink, modifier = Modifier.weight(1f))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            RoundButton(label = "Fewer", onClick = less) { Text("−", style = Brand.font(20, FontWeight.Bold), color = c.brass) }
            RoundButton(label = "More", onClick = more) { Text("+", style = Brand.font(20, FontWeight.Bold), color = c.brass) }
        }
    }
}

@Composable
private fun RenameKey(current: String, onClose: () -> Unit, onSave: (String) -> Unit) {
    val c = Brand.c
    var text by remember { mutableStateOf(current) }
    androidx.compose.ui.window.Dialog(onDismissRequest = onClose) {
        Column(Modifier.clip(RoundedCornerShape(18.dp)).background(c.bg).padding(20.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("Name this KEY", style = Brand.font(20, FontWeight.Bold), color = c.ink)
            Field("Name", text, { text = it })
            BrandButton("SAVE") { onSave(text) }
            BrandButton("CANCEL", filled = false) { onClose() }
        }
    }
}
