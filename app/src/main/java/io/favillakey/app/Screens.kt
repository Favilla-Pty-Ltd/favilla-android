// Screens.kt - the pairing page and the VAULT accounts page.
// The twins of the pairing card in the iPhone app's App/LinkSettingsView.swift
// and of App/AccountsView.swift (one account, one row; a login's page).
package io.favillakey.app

import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.graphics.Color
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import io.favillakey.protocol.KeyMenu
import io.favillakey.protocol.Accounts
import io.favillakey.protocol.AppChannel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// ---- Pairing

@Composable
fun PairScreen(m: AppModel) {
    val c = Brand.c
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp)) {
        SectionLabel("Your KEY", Modifier.padding(top = 28.dp, bottom = 12.dp))
        Card {
            val step = m.pairStep
            val code = m.pairCode
            when {
                m.pairDone -> {
                    Text("Paired with your KEY.", style = Brand.font(18, FontWeight.SemiBold), color = c.ink)
                    Text("This phone and your KEY now share a locked channel. Nothing else on the phone can ask the KEY for anything.", style = Brand.body, color = c.grey, modifier = Modifier.padding(top = 8.dp, bottom = 16.dp))
                    BrandButton("OPEN VAULT") { m.go(Screen.Vault) }
                    Spacer(Modifier.height(10.dp))
                    BrandButton("HOME", filled = false) { m.go(Screen.Home) }
                }
                code != null -> {
                    Text("Check the number", style = Brand.font(18, FontWeight.SemiBold), color = c.ink)
                    Text("Your KEY shows a number under PAIR THE APP. If it is the same as this one, press ENTER on the KEY.", style = Brand.body, color = c.grey, modifier = Modifier.padding(top = 8.dp))
                    Text(code, style = Brand.font(44, FontWeight.Bold, 3.0), color = c.ink, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(vertical = 26.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Spinner(20.dp)
                        Text("Waiting for ENTER on the KEY", style = Brand.font(15, FontWeight.SemiBold), color = c.ink)
                    }
                    Text("A different number? Press BACK on the KEY: something else is trying to pair.", style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 14.dp))
                }
                step != null -> {
                    Text("Pairing with your KEY", style = Brand.font(18, FontWeight.SemiBold), color = c.ink)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 14.dp)) {
                        Spinner(20.dp)
                        Text(step, style = Brand.font(15, FontWeight.SemiBold), color = c.ink)
                    }
                    Text("If the phone asks to pair over Bluetooth, check its number against the one the KEY shows, then accept on both.", style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 14.dp))
                }
                else -> {
                    Text(if (m.paired) "Pair this phone with your KEY again." else "Your KEY isn't paired with this phone.", style = Brand.font(18, FontWeight.SemiBold), color = c.ink)
                    Text("On the KEY: ${KeyMenu.pairAPhone()}, then tap your KEY below. If the phone asks for a number, check it against the one the KEY shows.", style = Brand.body, color = c.grey, modifier = Modifier.padding(top = 8.dp, bottom = 12.dp))
                    m.pairError?.let { Text(it, style = Brand.small, color = c.danger, modifier = Modifier.padding(bottom = 12.dp)) }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(bottom = 10.dp)) {
                        Spinner(20.dp)
                        Text(if (m.found.isEmpty()) "Looking for KEYs nearby" else "Tap your KEY", style = Brand.font(16, FontWeight.SemiBold), color = c.ink)
                    }
                    if (m.found.isEmpty()) Text("Nothing yet? The KEY needs its Bluetooth on (App only, or App and keyboard) and PAIR A PHONE open on its screen.", style = Brand.small, color = c.grey, modifier = Modifier.padding(bottom = 10.dp))
                    for (k in m.found) {
                        Row(
                            Modifier.fillMaxWidth().padding(bottom = 10.dp).clip(RoundedCornerShape(12.dp)).border(1.dp, c.brass.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
                                .clickable { m.pairWith(k) }.padding(horizontal = 16.dp, vertical = 13.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            Icon(Glyph.Key, c.brass, 26.dp)
                            Column(Modifier.weight(1f)) {
                                Text(k.name, style = Brand.font(17, FontWeight.SemiBold), color = c.ink)
                                Text(k.signal, style = Brand.small, color = c.grey)
                            }
                            Icon(Glyph.Chevron, c.grey, 18.dp)
                        }
                    }
                    BrandButton("SEARCH AGAIN", filled = false) { m.withBluetooth { m.search() } }
                    Spacer(Modifier.height(10.dp))
                    BrandButton("CANCEL", filled = false) { m.go(Screen.Home) }
                    if (m.paired) Text("Forget the app's pairing", style = Brand.font(15), color = c.danger, modifier = Modifier.padding(top = 22.dp, bottom = 6.dp).clickable { m.forgetPairing() })
                }
            }
        }
    }
}

// ---- VAULT: accounts

@Composable
fun VaultScreen(m: AppModel) {
    val c = Brand.c
    val open = m.open
    if (open != null) { AccountPage(m, open); return }
    if (m.importPlan != null) { ImportScreen(m); return }
    if (m.importStart) { ImportStartScreen(m); return }
    if (m.folderShown) { FolderScreen(m); return }
    if (m.backupShown) { BackupScreen(m); return }
    if (m.browsersShown) { BrowsersScreen(m); return }
    if (m.linkShown) { BrowserLinkScreen(m); return }
    if (m.adding) { AddPage(m); return }
    val page = m.page
    val logins = page.logins
    val health = Accounts.VaultHealth(logins.mapNotNull { it.login })
    val shown = logins.filter { r ->
        when (m.filter) { 1 -> Accounts.needsAttention(r.login?.health); 2 -> r.login?.health?.hasCode == true; else -> true }
    }
    // The simpler page (26 Dec 2026, firmware issue #165): search, three tiles, the score, the list.
    var query by remember { mutableStateOf("") }
    var plus by remember { mutableStateOf(Demo.mode == "vault-plus") }
    var more by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf<BtcInfo?>(null) }
    val q = query.trim().lowercase()
    fun hit(r: Accounts.Row) = q.isEmpty() || r.site.lowercase().contains(q) || r.user.lowercase().contains(q)
    info?.let { InfoSheet(it) { info = null } }
    if (plus) FootSheet("Add or sign in", { plus = false }) {
        SimpleRow("plus", "New account", "Save a login on your KEY", big = false) { plus = false; m.error = null; m.notice = null; m.made = ""; m.adding = true }
        SimpleRow("monitor", "Sign in on a computer", "Scan the browser's code", big = false) { plus = false; m.openLink() }
        SimpleRow("download", KeyMenu.Import.TITLE, "From another password app", big = false) { plus = false; m.openImport() }
        DropHeader("more", "More", more) { more = !more }
        if (more) {
            SimpleRow("refresh", "Read the list again", big = false) { plus = false; m.refresh() }
            SimpleRow("gear", "Settings", big = false) { plus = false; m.go(Screen.Settings) }
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        TopBar(
            left = { BackRound("Home") { m.go(Screen.Home) } },
            right = { RoundButton(label = "Add or sign in", onClick = { more = false; plus = true }) { MenuIcon("plus", c.brass, 20.dp) } },
        )
        Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Vault", style = Simple.title, color = c.ink)
            // AutoFill is off: one quiet row, with a way to put it away (firmware issue #176).
            AutoFillRow(m)
            // Search, always there, with the mic for "say a login" in it.
            val box = RoundedCornerShape(14.dp)
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(box).background(c.card).border(1.dp, c.line, box).padding(start = 14.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MenuIcon("search", c.grey, 18.dp)
                Box(Modifier.weight(1f)) {
                    if (m.listening) Text("Listening. Say: sign in to, then the site", style = Brand.font(15), color = c.brass, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    else if (query.isEmpty()) Text("Search", style = Brand.font(17), color = c.grey)
                    androidx.compose.foundation.text.BasicTextField(query, { query = it }, singleLine = true, textStyle = Brand.font(17).copy(color = c.ink),
                        cursorBrush = androidx.compose.ui.graphics.SolidColor(c.brass), modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Search your logins" })
                }
                if (m.voiceOffered) Box(Modifier.size(44.dp).clip(RoundedCornerShape(22.dp)).background(if (m.listening) c.brass else Color.Transparent).clickable(enabled = !m.busy && !m.listening) { m.voiceSignIn() }.semantics { contentDescription = if (m.listening) "Listening" else "Say a login" }, contentAlignment = Alignment.Center) { MenuIcon("mic", if (m.listening) c.bg else c.brass, 20.dp) }
            }
            // What the mic needs, where the owner is looking (firmware issue #166).
            m.voiceNote?.let { note ->
                Text(note, style = Brand.small, color = c.grey)
                if (m.voiceModel != null && !m.voiceFetching) ChipButton("mic", "Get the voice model") { m.fetchVoiceModel() }
            }
            // Sealed folder, Backup and Computers at the top, so none is a scroll away.
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val files = m.folder.sealedCount
                QuickTile("lock", "Sealed folder", when (m.folder.phase) { FolderStore.Phase.ABSENT -> "Empty"; FolderStore.Phase.OPEN -> "Open"; else -> if (files == 1) "1 file" else "$files files" }, Modifier.weight(1f)) { m.openFolder() }
                val i = m.vaultInfo
                QuickTile("backup", "Backup", if (i == null) "Open" else if (i.lastBackup <= 0) "Never" else SimpleDateFormat("d MMM", Locale.forLanguageTag("en-AU")).format(Date(i.lastBackup * 1000)), Modifier.weight(1f)) { m.openBackup() }
                val n = BrowserStore.browsers.size
                QuickTile("monitor", "Computers", if (n == 0) "None yet" else "$n paired", Modifier.weight(1f)) { m.error = null; m.notice = null; m.browsersShown = true }
            }
            // The score, the breach check and the (i).
            val card = RoundedCornerShape(16.dp)
            Row(Modifier.fillMaxWidth().clip(card).background(c.card).border(1.dp, c.line, card).padding(start = 14.dp, end = 4.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                StrengthRing(health.strongShare)
                Column(Modifier.weight(1f)) {
                    Text(if (!m.loaded) "Accounts" else "${health.strong} of ${health.total} strong", style = Brand.font(17, FontWeight.SemiBold), color = c.ink, maxLines = 1)
                    Text(
                        if (!m.loaded) "Not read from the KEY yet" else if (health.attention > 0) "${health.attention} need attention" else "Nothing needs attention",
                        style = Brand.font(14), color = if (health.attention > 0) c.danger else c.grey, maxLines = 1,
                    )
                }
                Box(Modifier.size(44.dp).clip(RoundedCornerShape(22.dp)).clickable(enabled = !m.busy) { if (m.loaded && page.logins.isNotEmpty()) m.checkBreaches() else m.refresh() }.semantics { contentDescription = "Check for breaches" }, contentAlignment = Alignment.Center) {
                    if (m.loading != null) Spinner(18.dp) else MenuIcon("refresh", c.brass, 20.dp)
                }
                InfoButton("About the score") { info = BtcInfo.Score }
            }

            m.loading?.let { Text(it, style = Brand.small, color = c.grey) }
            m.asking?.let { AskingCard(it) }
            Messages(m)
            val d = m.dup
            if (d != null && d.extras > 0 && m.asking == null) TidyCard(m, d)
            // A changed password waiting for its answer: Test it, No, It works (firmware issue #184).
            val waiting = m.waitingChanges
            if (waiting.isNotEmpty()) {
                Card {
                    SectionLabel(KeyMenu.OldCopy.cardTitle(waiting.size))
                    for ((login, old) in waiting) {
                        Spacer(Modifier.height(12.dp))
                        Text(login.site, style = Brand.font(16, FontWeight.SemiBold), color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (login.user.isNotEmpty()) Text(login.user, style = Brand.small, color = c.grey, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Spacer(Modifier.height(10.dp))
                        ThreeAnswers(m, login, old)
                    }
                    Text(KeyMenu.OldCopy.HINT, style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 12.dp))
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip("All", null, m.filter == 0) { m.filter = 0 }
                FilterChip("Needs attention", health.attention.takeIf { it > 0 }, m.filter == 1) { m.filter = 1 }
                FilterChip("Has a code", null, m.filter == 2) { m.filter = 2 }
            }

            val listed = shown.filter { hit(it) }
            if (listed.isNotEmpty()) Card(padding = 0.dp) {
                for ((i, r) in listed.withIndex()) {
                    if (i > 0) Hairline()
                    AccountRow(r) { m.error = null; m.notice = null; m.changing = false; m.loginSub = null; m.open = r }
                }
            } else if (m.loaded && m.filter == 0 && q.isEmpty() && logins.isEmpty() && !m.importOfferPutAway) {
                // A new owner's first job (firmware issue #177): offered where the vault is empty, with "Not now".
                Card {
                    Text(KeyMenu.Import.TITLE, style = Brand.font(20, FontWeight.SemiBold), color = c.ink)
                    Text(KeyMenu.Import.LINE, style = Brand.font(15), color = c.grey, modifier = Modifier.padding(top = 4.dp, bottom = 14.dp))
                    BrandButton(KeyMenu.Import.TITLE.uppercase(), enabled = !m.busy) { m.openImport() }
                    Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { m.putImportOfferAway() }, contentAlignment = Alignment.Center) {
                        Text(KeyMenu.Import.NOT_NOW, style = Brand.font(15, FontWeight.SemiBold), color = c.grey)
                    }
                }
            } else if (m.loaded) Text(if (m.filter == 0 && q.isEmpty()) "No logins on your KEY yet. Add one with the plus." else "None.", style = Brand.body, color = c.grey)

            val keysOnly = page.passkeyOnly.filter { hit(it) }
            if (keysOnly.isNotEmpty() && m.filter == 0) {
                SectionLabel("Passkeys only", color = c.grey, modifier = Modifier.padding(top = 4.dp))
                Card(padding = 0.dp) {
                    for ((i, r) in keysOnly.withIndex()) {
                        if (i > 0) Hairline()
                        AccountRow(r) { m.error = null; m.notice = null; m.changing = false; m.loginSub = null; m.open = r }
                    }
                }
            }
            Spacer(Modifier.height(28.dp))
        }
    }
}

/** One of the three tiles at the top of VAULT: an icon, a name, one word of state. */
@Composable
fun QuickTile(icon: String, name: String, sub: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val c = Brand.c
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier.clip(shape).background(c.card).border(1.dp, c.line, shape).clickable(onClick = onClick).padding(start = 6.dp, end = 6.dp, top = 12.dp, bottom = 10.dp)
            .semantics(mergeDescendants = true) { contentDescription = "$name, $sub" },
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        MenuIcon(icon, c.brass, 22.dp)
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(name, style = Brand.font(14, FontWeight.SemiBold), color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(sub, style = Brand.font(13), color = c.grey, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** The ring: the share of accounts that are strong. */
@Composable
fun StrengthRing(share: Double) {
    val c = Brand.c
    Box(Modifier.size(58.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val w = 5.dp.toPx()
            val inset = Offset(w / 2, w / 2)
            val sz = Size(size.width - w, size.height - w)
            drawArc(c.line, 0f, 360f, false, topLeft = inset, size = sz, style = Stroke(w))
            drawArc(c.brassFill, -90f, (360 * share).toFloat(), false, topLeft = inset, size = sz, style = Stroke(w, cap = StrokeCap.Round))
        }
        Text("${Math.round(share * 100)}%", style = Brand.font(13, FontWeight.Bold), color = c.ink)
    }
}

@Composable
fun FilterChip(text: String, count: Int?, on: Boolean, onClick: () -> Unit) {
    val c = Brand.c
    Row(
        Modifier.clip(RoundedCornerShape(50)).background(if (on) c.brassFill else c.card).then(if (on) Modifier else Modifier.border(1.dp, c.line, RoundedCornerShape(50)))
            .clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 9.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(text, style = Brand.font(14, FontWeight.SemiBold), color = if (on) c.onBrass else c.ink, maxLines = 1)
        if (count != null) Text("$count", style = Brand.font(14, FontWeight.Bold), color = if (on) c.onBrass else c.danger)
    }
}

@Composable
fun AccountRow(r: Accounts.Row, onClick: () -> Unit) {
    val c = Brand.c
    val h = r.login?.health
    val facts = ArrayList<String>()
    if (r.user.isNotEmpty()) facts.add(r.user)
    if (h?.hasCode == true) facts.add("2FA code linked")
    val n = r.passkeys.size
    if (n > 0) facts.add(if (r.login != null) "Password · $n passkey" + (if (n > 1) "s" else "") else "$n passkey" + (if (n > 1) "s" else ""))
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 13.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        SiteTile(r.site)
        Column(Modifier.weight(1f)) {
            Text(r.site, style = Brand.font(17, FontWeight.SemiBold), color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(facts.joinToString(" · "), style = Brand.small, color = c.grey, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        val verdict = Accounts.verdict(h)
        when {
            h == null -> { }
            verdict == null -> Icon(Glyph.Check, c.good, 20.dp)
            else -> Pill(verdict, if (h.breached) Tone.Bad else if (h.reused || h.strength == 1) Tone.Warn else Tone.Quiet)
        }
    }
}

/** The KEY is waiting for the owner: what to do on it. */
@Composable
fun AskingCard(text: String) {
    val c = Brand.c
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).border(1.5.dp, c.brass, RoundedCornerShape(16.dp)).background(c.card).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Spinner(24.dp)
        Column {
            SectionLabel("On your KEY")
            Text(text, style = Brand.font(16, FontWeight.SemiBold), color = c.ink, modifier = Modifier.padding(top = 4.dp))
        }
    }
}

/** Extra copies of the same login (same site, username and password): the KEY counts them and removes them on a held ENTER. */
@Composable
fun TidyCard(m: AppModel, d: AppChannel.DupCount) {
    val c = Brand.c
    Card {
        Text(if (d.extras == 1) "1 extra copy of a login" else "${d.extras} extra copies of logins", style = Brand.font(16, FontWeight.SemiBold), color = c.ink)
        var t = "The same site, username and password, saved more than once. Your KEY compares them itself and keeps one of each."
        if (d.choices > 0) t += " ${d.choices} with different passwords " + (if (d.choices == 1) "is" else "are") + " left alone."
        Text(t, style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 6.dp, bottom = 14.dp))
        BrandButton("TIDY ON THE KEY", enabled = !m.busy) { m.tidy() }
    }
}

// ---- One account's page

fun dateTimeText(unix: Long): String? =
    if (unix <= 0) null else SimpleDateFormat("d MMM yyyy, h:mm a", Locale.forLanguageTag("en-AU")).format(Date(unix * 1000))

/** VAULT > Vault backup (firmware issue #131, 19 Dec 2026): the twin of the
 *  iPhone app's Settings > BACKUP > Vault backup page. */
@Composable
fun BackupScreen(m: AppModel) {
    val c = Brand.c
    val i = m.vaultInfo
    // The simpler page (firmware issue #165): what the KEY needs as a strip, Restore behind a drop-down, the rest behind the (i).
    var info by remember { mutableStateOf<BtcInfo?>(null) }
    var restoreOpen by remember { mutableStateOf(false) }
    info?.let { InfoSheet(it) { info = null } }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
        Row(Modifier.fillMaxWidth().padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            BackRound("Back to the Vault") { m.backupShown = false }
            Spacer(Modifier.weight(1f))
            InfoButton("About the backup") { info = BtcInfo.Backup }
        }
        Text("Backup", style = Simple.title, color = c.ink)
        Spacer(Modifier.height(12.dp))
        val shape = RoundedCornerShape(16.dp)
        Row(Modifier.fillMaxWidth().clip(shape).background(c.card).border(1.dp, c.line, shape).padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Box(Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)).background(c.bg), contentAlignment = Alignment.Center) {
                MenuIcon(if (i != null && i.lastBackup > 0 && !i.dirty) "checkcircle" else "cloud", if (i != null && i.lastBackup > 0 && !i.dirty) c.good else c.brass, 24.dp)
            }
            Column(Modifier.weight(1f)) {
                Text(if (i == null) "Not read from the KEY yet" else if (i.lastBackup <= 0) "Never backed up" else if (i.dirty) "Changes since the last backup" else "Backed up",
                    style = Brand.font(17, FontWeight.SemiBold), color = c.ink)
                Text(if (i == null) "KEY in VAULT, PIN in" else (dateTimeText(i.lastBackup) ?: "No backup yet") + ", ${i.records} record${if (i.records == 1) "" else "s"}",
                    style = Brand.font(14), color = c.grey)
            }
        }
        m.vaultNote?.let { Text(it, style = Brand.small, color = c.brass, modifier = Modifier.padding(top = 8.dp)) }
        Spacer(Modifier.height(12.dp))
        m.loading?.let { Text(it, style = Brand.small, color = c.grey, modifier = Modifier.padding(bottom = 12.dp)) }
        m.asking?.let { AskingCard(it); Spacer(Modifier.height(12.dp)) }
        Messages(m, Modifier.padding(bottom = 12.dp))
        BrandButton(if (m.loading != null) "WORKING" else "BACK UP NOW", enabled = !m.busy) { m.vaultBackup() }
        Spacer(Modifier.height(12.dp))
        OnYourKey(KeyMenu.Prompt.Backup)
        Spacer(Modifier.height(12.dp))
        DropHeader("restore", "Restore", restoreOpen) { restoreOpen = !restoreOpen }
        if (restoreOpen) {
            Text("Puts the last backup back on this KEY. The KEY asks before it changes anything.", style = Brand.font(14), color = c.grey, modifier = Modifier.padding(vertical = 8.dp))
            BrandButton("RESTORE", filled = false, enabled = !m.busy) { m.vaultRestore() }
        }
        Spacer(Modifier.height(8.dp))
        SimpleRow("refresh", "Ask the KEY again", big = false) { if (!m.busy) m.vaultCheck(quiet = false) }
        if (i != null) Text("Relay ${i.relay}", style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 12.dp))
        Spacer(Modifier.height(28.dp))
    }
}

fun dateText(unix: Long): String? =
    if (unix <= 0) null else SimpleDateFormat("d MMM yyyy", Locale.forLanguageTag("en-AU")).format(Date(unix * 1000))

/** One action on a login's page (firmware issue #167): its icon, its name, its state under it. */
@Composable
private fun LoginRow(icon: String, title: String, sub: String? = null, subColor: Color = Brand.c.grey, danger: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val c = Brand.c
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(enabled = enabled, onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Box(Modifier.width(28.dp), contentAlignment = Alignment.Center) { MenuIcon(icon, if (danger) c.danger else c.brass, 21.dp) }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = Brand.font(17, FontWeight.SemiBold), color = if (danger) c.danger else c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (sub != null) Text(sub, style = Brand.font(14), color = subColor, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (!danger || sub != null) MenuIcon("right", c.grey, 16.dp)
    }
}

@Composable
private fun LoginGroup(urgent: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    val c = Brand.c
    val shape = RoundedCornerShape(16.dp)
    Column(Modifier.fillMaxWidth().clip(shape).background(c.card).border(1.dp, if (urgent) c.danger else c.line, shape), content = content)
}

@Composable
private fun NumberedSteps(steps: List<String>) {
    val c = Brand.c
    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
        for ((i, t) in steps.withIndex()) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Box(Modifier.size(32.dp).border(1.dp, c.brass, RoundedCornerShape(16.dp)), contentAlignment = Alignment.Center) { Text("${i + 1}", style = Brand.font(16, FontWeight.SemiBold), color = c.brass) }
            Text(t, style = Brand.font(16), color = c.ink, modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun FootLine() {
    val c = Brand.c
    Row(Modifier.fillMaxWidth().padding(vertical = 12.dp).semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        MenuIcon("lock", c.grey, 14.dp)
        Spacer(Modifier.width(8.dp))
        Text(KeyMenu.Login.FOOT, style = Brand.font(14), color = c.grey)
    }
}

/**
 * A login's page (firmware issue #167, the owner's design): every action is a row in plain view with its state
 * under it. Change password goes through the site first; Add a sign-in code, Websites and Edit details are
 * pages of their own (`m.loginSub`). = AccountSheet in the iPhone app's App/AccountsView.swift.
 */
@Composable
fun AccountPage(m: AppModel, r: Accounts.Row) {
    val c = Brand.c
    val e = r.login
    val h = e?.health
    var sure by remember(r.site, r.user) { mutableStateOf(false) }
    var newWebsite by remember(r.site, r.user) { mutableStateOf("") }
    val sub = if (e == null) null else m.loginSub
    fun back() { when { m.changing -> { m.changing = false; m.made = "" }; m.loginSub != null -> m.loginSub = null; else -> m.open = null } }
    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Box(Modifier.fillMaxWidth().padding(vertical = 14.dp)) {
                Box(Modifier.align(Alignment.CenterStart)) { BackRound(if (sub == null && !m.changing) "Back to the Vault" else "Back") { back() } }
                Box(Modifier.align(Alignment.Center)) { Lockup(mark = 20, word = 15) }
            }
            if (e != null && m.changing) { ChangePassword(m, e); return@Column }
            if (e != null && sub == "change") {
                // Change password goes through the site first (the owner: the real way is through the site's account).
                val host = KeyMenu.ChangeLink.host(e.site)
                Text("Change password", style = Simple.title, color = c.ink, modifier = Modifier.padding(bottom = 20.dp))
                NumberedSteps(KeyMenu.Login.changeSteps(android = true))
                Spacer(Modifier.height(20.dp))
                if (host != null) { BrandButton(if (m.opening) "OPENING" else "OPEN " + host.uppercase(), enabled = !m.opening) { m.openChangePage(host) }; Spacer(Modifier.height(10.dp)) }
                BrandButton("MAKE THE NEW PASSWORD", filled = host == null, enabled = !m.busy) { m.error = null; m.notice = null; m.made = ""; m.changing = true; m.makePassword() }
                Row(Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    MenuIcon("refresh", c.grey, 14.dp); Spacer(Modifier.width(8.dp))
                    Text(KeyMenu.Login.KEEPS_OLD, style = Brand.font(14), color = c.grey)
                }
                Messages(m, Modifier.padding(top = 14.dp))
                Spacer(Modifier.height(24.dp))
                LoginGroup { LoginRow("checkcircle", "Already changed it on the site?", "Save the new password to your KEY", enabled = !m.busy) { m.error = null; m.notice = null; m.made = ""; m.changing = true } }
                Spacer(Modifier.height(24.dp))
                return@Column
            }
            if (e != null && sub == "code") {
                Text("Add a sign-in code", style = Simple.title, color = c.ink, modifier = Modifier.padding(bottom = 20.dp))
                NumberedSteps(KeyMenu.Login.addCodeSteps)
                Spacer(Modifier.height(20.dp))
                // The KEY's own path, as words: VAULT > CODES > ADD A CODE > SCAN QR.
                val strip = RoundedCornerShape(16.dp)
                Column(Modifier.fillMaxWidth().clip(strip).background(Color.Black).border(1.dp, Color(0xFF3A3732), strip).padding(horizontal = 12.dp, vertical = 14.dp)
                    .clearAndSetSemantics { contentDescription = KeyMenu.Login.addCodeSpoken }, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("ON YOUR KEY", style = Brand.font(13, FontWeight.SemiBold, 1.5), color = Color(0xFFC9A45C))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        val path = KeyMenu.Login.addCodePath
                        for ((i, name) in path.withIndex()) {
                            if (i > 0) MenuIcon("right", Color(0xFF8C857C), 14.dp)
                            val last = i == path.size - 1
                            Text(name, style = Brand.font(14, FontWeight.SemiBold), color = if (last) Color(0xFF0E0D0C) else Color(0xFFF4F2EE), maxLines = 1, softWrap = false,
                                modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(if (last) Color(0xFFC9A45C) else Color(0xFF1A1817)).padding(horizontal = 9.dp, vertical = 8.dp))
                        }
                    }
                }
                Spacer(Modifier.height(24.dp))
                return@Column
            }
            if (e != null && sub == "websites") {
                Text(if (r.passkeys.isEmpty()) "Websites" else "Websites and passkeys", style = Simple.title, color = c.ink, modifier = Modifier.padding(bottom = 16.dp))
                if (r.passkeys.isNotEmpty()) {
                    SectionLabel("Passkeys", color = c.grey, modifier = Modifier.padding(bottom = 10.dp))
                    Card(padding = 0.dp) {
                        for ((i, k) in r.passkeys.withIndex()) {
                            if (i > 0) Hairline()
                            Row(Modifier.padding(horizontal = 16.dp, vertical = 13.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Icon(Glyph.Key, c.brass, 22.dp)
                                Column(Modifier.weight(1f)) {
                                    Text(k.user.ifEmpty { r.user.ifEmpty { "Passkey" } }, style = Brand.font(16), color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text("On ${k.site} · id ending " + (k.credentialId?.takeLast(3)?.joinToString("") { "%02x".format(it.toInt() and 0xFF) } ?: "?"), style = Brand.small, color = c.grey)
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(18.dp))
                }
                SectionLabel("Websites", color = c.grey, modifier = Modifier.padding(bottom = 10.dp))
                val also = e.websites
                Card {
                    Text(e.site, style = Brand.font(16), color = c.ink)
                    if (!e.sited || also == null) Text("The KEY hasn't read this login's other websites since it was unlocked.", style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 6.dp))
                    else for (w in also) {
                        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(w, style = Brand.font(16), color = c.ink, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("Remove", style = Brand.small, color = c.brass,
                                modifier = Modifier.clickable(enabled = !m.busy) { m.also(false, e, w) }.padding(start = 12.dp, top = 4.dp, bottom = 4.dp))
                        }
                    }
                    if (e.sited) {
                        Spacer(Modifier.height(12.dp))
                        Field("Add a website", newWebsite, { newWebsite = it }, hint = "another-name.com")
                        Spacer(Modifier.height(10.dp))
                        BrandButton("ADD ON THE KEY", filled = false, enabled = !m.busy && newWebsite.isNotBlank()) { m.also(true, e, newWebsite); newWebsite = "" }
                        Text("One login covers all of these. Adding or removing a website holds ENTER on the KEY.", style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 10.dp))
                    }
                }
                m.asking?.let { Spacer(Modifier.height(14.dp)); AskingCard(it) }
                Messages(m, Modifier.padding(top = 14.dp))
                Spacer(Modifier.height(24.dp))
                return@Column
            }
            if (e != null && sub == "edit") {
                var site by remember(r.site, r.user) { mutableStateOf(e.site) }
                var user by remember(r.site, r.user) { mutableStateOf(e.user) }
                var note by remember(r.site, r.user) { mutableStateOf("") }
                Text("Edit details", style = Simple.title, color = c.ink, modifier = Modifier.padding(bottom = 16.dp))
                Card {
                    Field("Site", site, { site = it }, hint = "example.com")
                    Spacer(Modifier.height(14.dp))
                    Field("Username", user, { user = it }, hint = "you@example.com")
                    Spacer(Modifier.height(14.dp))
                    Field("Note", note, { note = it }, hint = "Leave blank to keep the current one")
                }
                // Where the password came from, and its date (they were on the login's page until #167).
                val from = when (h?.origin) { 3 -> "Imported from another password manager"; 1 -> "Made on this KEY"; else -> null }
                val line = listOfNotNull(from, dateText(e.updated)?.let { "Updated $it" }).joinToString(" · ")
                if (line.isNotEmpty()) Text(line, style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 12.dp))
                // One way to change a password (firmware issue #133): its own page, which keeps the old one until the new one works.
                Text("To change this login's password, go back and choose Change password.", style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 12.dp))
                m.loading?.let { Text(it, style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 14.dp)) }
                m.asking?.let { Spacer(Modifier.height(14.dp)); AskingCard(it) }
                Messages(m, Modifier.padding(top = 14.dp))
                Spacer(Modifier.height(14.dp))
                BrandButton("SAVE THE CHANGE ON THE KEY", enabled = !m.busy && site.isNotBlank()) { m.editLogin(e, site, user, note) }
                Spacer(Modifier.height(32.dp))
                return@Column
            }

            // The login itself.
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                SiteTile(r.site, 56.dp)
                Column {
                    Text(r.site, style = Simple.title, color = c.ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (r.user.isNotEmpty()) Text(r.user, style = Brand.font(16), color = c.grey, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Spacer(Modifier.height(14.dp))
            if (e == null) {
                Text("This account signs in with a passkey only. Passkeys are made and used from the site's own sign-in page.", style = Brand.small, color = c.grey)
                Spacer(Modifier.height(32.dp))
                return@Column
            }
            BrandButton(if (m.busy) "ASKING THE KEY" else "SIGN IN ON THE SITE", enabled = !m.busy) { m.signIn(e) }
            m.loading?.let { Text(it, style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 14.dp)) }
            m.asking?.let { Spacer(Modifier.height(14.dp)); AskingCard(it) }
            Messages(m, Modifier.padding(top = 14.dp))
            val old = m.oldCopy(e)
            if (old != null) {
                // The KEY kept the old password on a change: the same three answers as the Vault page's card.
                SectionLabel(KeyMenu.OldCopy.cardTitle(1), modifier = Modifier.padding(top = 14.dp, bottom = 10.dp))
                Card {
                    Text("You changed this password. The KEY is keeping the old one until you say whether the site took the new one.", style = Brand.body, color = c.ink)
                    Spacer(Modifier.height(12.dp))
                    ThreeAnswers(m, e, old)
                    Text(KeyMenu.OldCopy.HINT, style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 12.dp))
                }
            }
            if (Accounts.isOld(e)) {
                // An old copy whose login is gone (firmware issue #184): it is the only password for its site.
                Spacer(Modifier.height(14.dp))
                WarnCard(KeyMenu.OldCopy.ONLY_ONE, KeyMenu.OldCopy.ONLY_ONE_MORE)
                Spacer(Modifier.height(12.dp))
                BrandButton(KeyMenu.OldCopy.PUT_IT_BACK, enabled = !m.busy) { m.putBackOnly(e) }
                Spacer(Modifier.height(14.dp))
                LoginGroup {
                    LoginRow("eye", "Show on the KEY", "The KEY's screen shows the password", enabled = !m.busy) { m.showOnKey(e) }
                    Hairline()
                    if (!sure) LoginRow("trash", "Delete from the KEY", danger = true, enabled = !m.busy) { sure = true }
                    else LoginRow("trash", "Tap again to delete", KeyMenu.OldCopy.ONLY_ONE + " Then hold ENTER on the KEY. It can't be undone", subColor = c.danger, danger = true, enabled = !m.busy) { sure = false; m.delete(e) }
                }
                Spacer(Modifier.height(32.dp))
                return@Column
            }
            Spacer(Modifier.height(14.dp))
            val (state, urgent) = KeyMenu.Login.passwordState(h?.breached == true, h?.reused == true, h?.strength ?: 0)
            fun change() { m.error = null; m.notice = null; m.made = ""; m.loginSub = "change" }
            // Something to fix: Change password moves above the rest, with a red edge, and says which.
            if (urgent) { LoginGroup(urgent = true) { LoginRow("alert", "Change password", state, subColor = c.danger) { change() } }; Spacer(Modifier.height(14.dp)) }
            LoginGroup {
                if (h?.hasCode == true) LoginRow("code", "Get sign-in code", "From the KEY. Copied for 2 minutes", enabled = !m.busy) { m.copyCode(e) }
                else LoginRow("code", "Add a sign-in code", "For sites with two-factor") { m.loginSub = "code" }
                if (!urgent) { Hairline(); LoginRow("password", "Change password", state, subColor = if (state == "Strong") c.good else c.grey) { change() } }
                Hairline()
                LoginRow("shield", "Check for breaches", KeyMenu.Login.breachState(h?.breached == true, h?.checked == true),
                    subColor = if (h?.breached == true) c.danger else if (h?.checked == true) c.good else c.grey, enabled = !m.busy) { m.checkBreaches() }
            }
            Spacer(Modifier.height(14.dp))
            LoginGroup {
                LoginRow("globe", if (r.passkeys.isEmpty()) "Websites" else "Websites and passkeys",
                    KeyMenu.Login.websitesState(e.site, 1 + (e.websites?.size ?: 0), r.passkeys.size)) { m.loginSub = "websites" }
                Hairline()
                LoginRow("pencil", "Edit details", "Site, username, note", enabled = !m.busy) { m.made = ""; m.loginSub = "edit" }
                Hairline()
                LoginRow("eye", "Show on the KEY", "The KEY's screen shows the password", enabled = !m.busy) { m.showOnKey(e) }
                Hairline()
                if (!sure) LoginRow("trash", "Delete from the KEY", danger = true, enabled = !m.busy) { sure = true }
                else LoginRow("trash", "Tap again to delete", (if (old != null) KeyMenu.OldCopy.DELETE_KEEPS_OLD + " " else "") + "Then hold ENTER on the KEY. It can't be undone", subColor = c.danger, danger = true, enabled = !m.busy) { sure = false; m.delete(e) }
            }
            Spacer(Modifier.height(12.dp))
        }
        if (e != null && !m.changing && (sub == null || sub == "websites")) FootLine()
    }
}

/** "Did the new password work?": Test it on its own row, outlined; No and It works side by side under it
 *  (firmware issue #184). No asks once before the KEY is asked. */
@Composable
fun ThreeAnswers(m: AppModel, login: AppChannel.ListEntry, old: AppChannel.ListEntry) {
    val c = Brand.c
    var asking by remember(old.site, old.user) { mutableStateOf(false) }
    if (asking) {
        Text(KeyMenu.OldCopy.ASK_BACK, style = Brand.font(16, FontWeight.SemiBold), color = c.ink)
        Text(KeyMenu.OldCopy.ASK_BACK_MORE, style = Brand.small, color = c.danger, modifier = Modifier.padding(top = 2.dp, bottom = 10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            BrandButton("KEEP THE NEW ONE", Modifier.weight(1f), filled = false) { asking = false }
            BrandButton("GO BACK", Modifier.weight(1f), enabled = !m.busy) { asking = false; m.putBack(old) }
        }
        return
    }
    // The new login, never the old copy: the KEY shows it and the site opens.
    BrandButton(KeyMenu.OldCopy.TEST.uppercase(), filled = false, enabled = !m.busy) { m.signIn(login) }
    Spacer(Modifier.height(10.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        BrandButton(KeyMenu.OldCopy.NO.uppercase(), Modifier.weight(1f), filled = false, enabled = !m.busy) { asking = true }
        BrandButton(KeyMenu.OldCopy.WORKS.uppercase(), Modifier.weight(1f), enabled = !m.busy) { m.newOneWorks(old) }
    }
}

/** Under a password box: PASTE (from the phone's clipboard) and Show or Hide. */
@Composable
fun PasswordTools(m: AppModel, reveal: Boolean, pasted: Boolean, onReveal: () -> Unit, onPaste: (String) -> Unit) {
    val c = Brand.c
    // Two chips under the box (firmware issue #165): Paste, and a strong one made on the KEY. Show or Hide is a small line.
    Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ChipButton("paste", "Paste", Modifier.weight(1f)) {
            if (!m.busy) { val t = m.clipboardText(); if (t == null) { m.error = "Nothing to paste: the phone's clipboard has no text." } else { m.error = null; onPaste(t) } }
        }
        ChipButton("wand", "Make a strong one", Modifier.weight(1.6f)) { if (!m.busy) m.makePassword() }
    }
    Text(if (reveal) "Hide the password" else "Show the password", style = Brand.font(15, FontWeight.SemiBold), color = c.brass,
        modifier = Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = onReveal).padding(horizontal = 4.dp, vertical = 12.dp))
    if (pasted) Text("Pasted. Cleared from the clipboard once the KEY saves it.", style = Brand.small, color = c.grey)
}

/** A login's page > Change password (firmware issue #133): one box, the old password kept until the new one works. */
@Composable
fun ColumnScope.ChangePassword(m: AppModel, e: AppChannel.ListEntry) {
    val c = Brand.c
    var pass by remember(e.site, e.user) { mutableStateOf("") }
    var pasted by remember(e.site, e.user) { mutableStateOf(false) }
    var reveal by remember(e.site, e.user) { mutableStateOf(false) }
    var keepOld by remember(e.site, e.user) { mutableStateOf(true) }
    if (m.made.isNotEmpty() && pass != m.made) { pass = m.made; pasted = false; reveal = true }
    val bytes = pass.toByteArray().size
    var info by remember { mutableStateOf<BtcInfo?>(null) }
    info?.let { InfoSheet(it) { info = null } }
    if (m.busy && m.asking != null || Demo.mode == "vault-change-key") {
        // The KEY's step is the whole page: what it shows, and that nothing changes without ENTER.
        Text("Hold ENTER on your KEY", style = Simple.title, color = c.ink, modifier = Modifier.padding(bottom = 12.dp))
        KeyWait(KeyMenu.Prompt.ChangeEntry, e.site, m.asking)
        Messages(m, Modifier.padding(top = 14.dp))
        Spacer(Modifier.height(32.dp))
        return
    }
    Text("Change password", style = Simple.title, color = c.ink, modifier = Modifier.padding(bottom = 12.dp))
    Card {
        Field("New password", pass, { pass = it; m.made = ""; pasted = false }, hint = "Type or paste it", password = true, reveal = reveal)
        PasswordTools(m, reveal, pasted, { reveal = !reveal }) { t -> pass = t; m.made = ""; pasted = true }
    }
    Spacer(Modifier.height(12.dp))
    val shape = RoundedCornerShape(16.dp)
    Row(
        Modifier.fillMaxWidth().clip(shape).background(c.card).border(1.dp, c.line, shape).padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text("Keep the old one as a spare", style = Brand.font(17, FontWeight.SemiBold), color = c.ink, modifier = Modifier.weight(1f))
        InfoButton("About the spare copy") { info = BtcInfo.Spare }
        androidx.compose.material3.Switch(checked = keepOld, onCheckedChange = { if (!m.busy) keepOld = it },
            colors = androidx.compose.material3.SwitchDefaults.colors(checkedTrackColor = c.brassFill, checkedThumbColor = c.ink, uncheckedTrackColor = c.bg, uncheckedThumbColor = c.grey, uncheckedBorderColor = c.line))
    }
    if (bytes > 128) Text("$bytes of 128 bytes the KEY holds for a password", style = Brand.small, color = c.danger, modifier = Modifier.padding(top = 10.dp))
    m.loading?.let { Text(it, style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 14.dp)) }
    Messages(m, Modifier.padding(top = 14.dp))
    Spacer(Modifier.height(16.dp))
    BrandButton("CHANGE ON THE KEY", enabled = !m.busy && pass.isNotEmpty() && bytes <= 128) { m.changePassword(e, pass, keepOld, pasted) }
    Spacer(Modifier.height(10.dp))
    BrandButton("CANCEL", filled = false, enabled = !m.busy) { m.changing = false; m.made = "" }
    Spacer(Modifier.height(32.dp))
}

@Composable
fun Fact(label: String, value: String, bad: Boolean, modifier: Modifier = Modifier) {
    val c = Brand.c
    Column(modifier.clip(RoundedCornerShape(12.dp)).background(c.card).padding(horizontal = 12.dp, vertical = 12.dp)) {
        Text(label.uppercase(), style = Brand.font(10, FontWeight.SemiBold, 1.6), color = c.grey, maxLines = 1)
        Text(value, style = Brand.font(15, FontWeight.SemiBold), color = if (bad) c.danger else c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
    }
}

@Composable
fun AddPage(m: AppModel) {
    val c = Brand.c
    var site by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var pasted by remember { mutableStateOf(false) }
    var reveal by remember { mutableStateOf(false) }
    if (m.made.isNotEmpty() && pass != m.made) { pass = m.made; pasted = false; reveal = true }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
        Row(Modifier.padding(vertical = 14.dp)) { BackRound("Back to the Vault") { m.adding = false; m.made = "" } }
        if (m.busy && m.asking != null) {
            Text("Hold ENTER on your KEY", style = Simple.title, color = c.ink, modifier = Modifier.padding(bottom = 12.dp))
            KeyWait(KeyMenu.Prompt.NewEntry, site.trim(), m.asking)
            Messages(m, Modifier.padding(top = 14.dp))
            return@Column
        }
        Text("New account", style = Simple.title, color = c.ink, modifier = Modifier.padding(bottom = 12.dp))
        Card {
            Field("Site", site, { site = it }, hint = "example.com")
            Spacer(Modifier.height(14.dp))
            Field("Username", user, { user = it }, hint = "you@example.com")
            Spacer(Modifier.height(14.dp))
            Field("Password", pass, { pass = it; m.made = ""; pasted = false }, hint = "Type or paste it", password = true, reveal = reveal)
            PasswordTools(m, reveal, pasted, { reveal = !reveal }) { t -> pass = t; m.made = ""; pasted = true }
        }
        m.loading?.let { Text(it, style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 14.dp)) }
        Messages(m, Modifier.padding(top = 14.dp))
        Spacer(Modifier.height(16.dp))
        BrandButton("ADD TO THE KEY", enabled = !m.busy && site.isNotBlank() && pass.isNotEmpty()) { m.save(site, user, pass, pasted) }
        Spacer(Modifier.height(32.dp))
    }
}

@Composable
fun ImportScreen(m: AppModel) {
    val c = Brand.c
    val plan = m.importPlan ?: return
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp)) {
        Row(Modifier.padding(vertical = 14.dp)) {
            Text("Close", style = Brand.font(15, FontWeight.SemiBold), color = c.brass,
                modifier = Modifier.clip(RoundedCornerShape(50)).border(1.dp, c.line, RoundedCornerShape(50)).clickable(enabled = !m.busy) { m.cancelImport() }.padding(horizontal = 18.dp, vertical = 12.dp))
        }
        Text(KeyMenu.Import.TITLE, style = Brand.headline, color = c.ink)
        Text("From ${plan.source}", style = Brand.font(15), color = c.grey, modifier = Modifier.padding(top = 2.dp))
        val phase = m.importPhase
        when (phase) {
            null -> {
                // Before anything is sent: how many go, how many are there already, how many do not fit.
                val k = plan.counts
                Text(KeyMenu.Import.summary(k.passwords, k.codes, k.already, k.noFit, k.noRoom), style = Brand.body, color = c.ink, modifier = Modifier.padding(top = 12.dp))
                if (plan.cutNotes > 0) Text("${plan.cutNotes} note${if (plan.cutNotes == 1) " was" else "s were"} shortened to fit.", style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 4.dp))
                if (m.importOther > 0) Text("${m.importOther} other item${if (m.importOther == 1) "" else "s"} (no password, cards, notes) left out.", style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 4.dp))
                Text(KeyMenu.Import.PASSKEYS, style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 10.dp))
                if (plan.skipped.isNotEmpty()) {
                    var showSkipped by remember { mutableStateOf(false) }
                    Spacer(Modifier.height(14.dp))
                    DropHeader("download", "Not coming (${plan.skipped.size})", showSkipped) { showSkipped = !showSkipped }
                    if (showSkipped) Card {
                        for (s in plan.skipped.take(40)) Text("${s.label}: ${s.why}", style = Brand.small, color = c.grey, modifier = Modifier.padding(vertical = 3.dp))
                        if (plan.skipped.size > 40) Text("and ${plan.skipped.size - 40} more", style = Brand.small, color = c.faint, modifier = Modifier.padding(top = 4.dp))
                    }
                }
                Spacer(Modifier.height(18.dp))
                BrandButton("SEND TO THE KEY", enabled = !m.busy) { m.runImport() }
                Messages(m, Modifier.padding(top = 12.dp))
            }
            is ImportPhase.Pin -> { Spacer(Modifier.height(18.dp)); AskingCard("Enter the VAULT PIN on the KEY, then press ENTER to open the import.") }
            is ImportPhase.Sending -> {
                Spacer(Modifier.height(18.dp))
                AskingCard("Saving on the KEY: ${phase.done} of ${phase.of}. Keep the KEY close.")
            }
            is ImportPhase.Finished -> {
                Text("Done", style = Brand.font(17, FontWeight.SemiBold), color = c.ink, modifier = Modifier.padding(top = 16.dp))
                Text("${phase.saved} saved on the KEY." +
                    (if (phase.kept.isNotEmpty()) " ${phase.kept.size} already there, kept." else ""), style = Brand.body, color = c.ink, modifier = Modifier.padding(top = 6.dp))
                if (phase.note.isNotEmpty()) Text(phase.note, style = Brand.small, color = c.brass, modifier = Modifier.padding(top = 6.dp))
                if (phase.failed.isNotEmpty()) {
                    SectionLabel("Not saved (${phase.failed.size})", color = c.grey, modifier = Modifier.padding(top = 18.dp, bottom = 8.dp))
                    Card { for (s in phase.failed.take(40)) Text("${s.label}: ${s.why}", style = Brand.small, color = c.grey, modifier = Modifier.padding(vertical = 3.dp)) }
                }
                // The old copies are still out there: said plainly, with what to do first.
                Spacer(Modifier.height(14.dp))
                if (m.importFile != null || m.importFileGone != null) {
                    WarnCard(if (m.importFileGone == true) "The file is deleted" else KeyMenu.Import.FILE_STILL,
                        when (m.importFileGone) { true -> null; false -> "Android would not let Favilla delete it. Delete it in the Files app."; else -> "It holds them in plain text." })
                    if (m.importFile != null && m.importFileGone == null) { Spacer(Modifier.height(8.dp)); BrandButton("DELETE THE FILE", filled = false) { m.deleteImportFile() } }
                    Spacer(Modifier.height(10.dp))
                }
                Text(KeyMenu.Import.STILL_THERE, style = Brand.body, color = c.ink)
                Text(KeyMenu.Import.PASSKEYS, style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 8.dp))
                Spacer(Modifier.height(18.dp))
                BrandButton("DONE") { m.cancelImport() }
            }
            is ImportPhase.Failed -> {
                Text(phase.why, style = Brand.body, color = c.danger, modifier = Modifier.padding(top = 16.dp))
                Spacer(Modifier.height(18.dp))
                BrandButton("CLOSE", filled = false) { m.cancelImport() }
            }
        }
        Spacer(Modifier.height(32.dp))
    }
}

/** Bring your passwords (firmware issue #177): the direct way first, a file second, and what the KEY needs said first. */
@Composable
fun ImportStartScreen(m: AppModel) {
    val c = Brand.c
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp)) {
        Row(Modifier.padding(vertical = 14.dp)) {
            Text("Close", style = Brand.font(15, FontWeight.SemiBold), color = c.brass,
                modifier = Modifier.clip(RoundedCornerShape(50)).border(1.dp, c.line, RoundedCornerShape(50)).clickable { m.importStart = false; m.importNote = null }.padding(horizontal = 18.dp, vertical = 12.dp))
        }
        Text(KeyMenu.Import.TITLE, style = Brand.headline, color = c.ink)
        Text(KeyMenu.Import.LINE, style = Brand.font(15), color = c.grey, modifier = Modifier.padding(top = 4.dp, bottom = 16.dp))
        // What the KEY needs, before the owner exports anything.
        OnYourKey(KeyMenu.Prompt.Backup)
        if (!m.loaded) {
            Text(KeyMenu.Import.NEED_VAULT, style = Brand.body, color = c.ink, modifier = Modifier.padding(top = 12.dp))
            Spacer(Modifier.height(12.dp))
            BrandButton("CHECK MY KEY", enabled = !m.busy) { m.refresh() }
            m.loading?.let { Text(it, style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 8.dp)) }
            Messages(m, Modifier.padding(top = 12.dp))
        } else {
            Spacer(Modifier.height(16.dp))
            BrandButton(KeyMenu.Import.FROM_APP.uppercase(), enabled = !m.busy && !m.importAsking) { m.onImportFromApp() }
            Text(KeyMenu.Import.appLine(true), style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 8.dp))
            m.importNote?.let { Text(it, style = Brand.body, color = c.danger, modifier = Modifier.padding(top = 12.dp)) }
            Spacer(Modifier.height(18.dp))
            Card(padding = 0.dp) {
                SimpleRow("download", KeyMenu.Import.FROM_FILE, KeyMenu.Import.FILE_LINE, big = false) { m.importNote = null; m.onPickImport() }
            }
        }
        Text(KeyMenu.Import.PASSKEYS, style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 18.dp))
        Spacer(Modifier.height(32.dp))
    }
}
