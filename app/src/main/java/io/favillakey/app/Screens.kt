// Screens.kt - the pairing page and the VAULT accounts page.
// The twins of the pairing card in the iPhone app's App/LinkSettingsView.swift
// and of App/AccountsView.swift (one account, one row; a login's page).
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
                    Text("On the KEY: Settings > Network > Pair a phone, then tap your KEY below. If the phone asks for a number, check it against the one the KEY shows.", style = Brand.body, color = c.grey, modifier = Modifier.padding(top = 8.dp, bottom = 12.dp))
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
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        TopBar(
            left = { RoundButton(label = "Settings", onClick = { m.go(Screen.Settings) }) { Icon(Glyph.Settings, c.brass) } },
            right = { RoundButton(label = "Add a login", onClick = { m.error = null; m.notice = null; m.made = ""; m.adding = true }) { Icon(Glyph.Plus, c.brass) } },
        )
        Column(Modifier.padding(horizontal = 18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 4.dp)) {
                StrengthRing(health.strongShare)
                Column(Modifier.weight(1f)) {
                    Text(if (!m.loaded) "Accounts" else "${health.strong} of ${health.total} strong", style = Brand.font(15, FontWeight.SemiBold), color = c.ink, maxLines = 1)
                    Text(
                        if (!m.loaded) "Not read from the KEY yet" else if (health.attention > 0) "${health.attention} need attention" else "Nothing needs attention",
                        style = Brand.small, color = if (health.attention > 0) c.danger else c.grey, maxLines = 1,
                    )
                }
                Row(
                    Modifier.clip(RoundedCornerShape(50)).border(1.dp, c.line, RoundedCornerShape(50)).clickable(enabled = !m.busy) { m.refresh() }.padding(horizontal = 14.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (m.loading != null) Spinner(16.dp) else Icon(Glyph.Refresh, c.brass, 16.dp)
                    Text("Refresh", style = Brand.font(14, FontWeight.SemiBold), color = c.grey)
                }
            }

            m.loading?.let { Text(it, style = Brand.small, color = c.grey) }
            m.asking?.let { AskingCard(it) }
            Messages(m)
            val d = m.dup
            if (d != null && d.extras > 0 && m.asking == null) TidyCard(m, d)

            if (m.loaded && page.logins.isNotEmpty())
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.weight(1f)) { BrandButton("CHECK BREACHES", filled = false, enabled = !m.busy) { m.checkBreaches() } }
                    Box(Modifier.weight(1f)) { BrandButton("VOICE SIGN-IN", filled = false, enabled = !m.busy) { m.voiceSignIn() } }
                }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip("All", null, m.filter == 0) { m.filter = 0 }
                FilterChip("Needs attention", health.attention.takeIf { it > 0 }, m.filter == 1) { m.filter = 1 }
                FilterChip("Has a code", null, m.filter == 2) { m.filter = 2 }
            }

            if (shown.isNotEmpty()) Card(padding = 0.dp) {
                for ((i, r) in shown.withIndex()) {
                    if (i > 0) Hairline()
                    AccountRow(r) { m.error = null; m.notice = null; m.changing = false; m.open = r }
                }
            } else if (m.loaded) Text(if (m.filter == 0) "No logins on your KEY yet. Add one with the plus." else "None.", style = Brand.body, color = c.grey)

            if (page.passkeyOnly.isNotEmpty() && m.filter == 0) {
                SectionLabel("Passkeys only", color = c.grey, modifier = Modifier.padding(top = 4.dp))
                Card(padding = 0.dp) {
                    for ((i, r) in page.passkeyOnly.withIndex()) {
                        if (i > 0) Hairline()
                        AccountRow(r) { m.error = null; m.notice = null; m.changing = false; m.open = r }
                    }
                }
            }
            SectionLabel("Files", color = c.grey, modifier = Modifier.padding(top = 10.dp))
            Card(padding = 0.dp) {
                ListRow("Sealed folder", when (m.folder.phase) {
                    FolderStore.Phase.ABSENT -> "Keep files, PDFs and photos encrypted, opened by your KEY"
                    FolderStore.Phase.LOCKED -> "${m.folder.sealedCount} sealed file${if (m.folder.sealedCount == 1) "" else "s"}, locked"
                    FolderStore.Phase.OPEN -> "Open"
                }) { m.openFolder() }
            }
            SectionLabel("Computers", color = c.grey, modifier = Modifier.padding(top = 10.dp))
            Card(padding = 0.dp) {
                ListRow("Sign in on a computer", "Scan the QR the Favilla button in your browser shows: sign up, change a password or sign in") { m.openLink() }
                Hairline()
                val n = BrowserStore.browsers.size
                ListRow("Paired browsers", if (n == 0) "None yet" else "$n paired") { m.error = null; m.notice = null; m.browsersShown = true }
            }
            SectionLabel("Backup", color = c.grey, modifier = Modifier.padding(top = 10.dp))
            Card(padding = 0.dp) {
                val i = m.vaultInfo
                ListRow("Vault backup", if (i == null) "Passkeys and passwords, through this phone to the vault relay"
                    else (dateTimeText(i.lastBackup)?.let { "Last backup $it" } ?: "Never backed up") + (if (i.dirty) " · changes since" else "")) { m.openBackup() }
            }
            Text(
                "Health is scored on the KEY when a password is saved or imported. The list is read over the app's locked channel; no password leaves the KEY to be shown here.",
                style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 14.dp, bottom = 28.dp),
            )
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
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp)) {
        Row(Modifier.padding(vertical = 14.dp)) {
            Text("Back", style = Brand.font(15, FontWeight.SemiBold), color = c.brass,
                modifier = Modifier.clip(RoundedCornerShape(50)).border(1.dp, c.line, RoundedCornerShape(50)).clickable { m.backupShown = false }.padding(horizontal = 18.dp, vertical = 12.dp))
        }
        Text("Vault backup", style = Brand.headline, color = c.ink)
        Spacer(Modifier.height(16.dp))
        Card {
            if (i != null) {
                Text("Last backup: " + (dateTimeText(i.lastBackup) ?: "never"), style = Brand.body, color = c.ink)
                Text(
                    "${i.records} record${if (i.records == 1) "" else "s"}" + (if (i.dirty) " · changes since the last backup" else "") + " · relay ${i.relay}",
                    style = Brand.small, color = if (i.dirty) c.brass else c.grey, modifier = Modifier.padding(top = 6.dp),
                )
            } else {
                Text("Ask the KEY for its backup state: Refresh, with the KEY in VAULT mode and its VAULT PIN in.", style = Brand.small, color = c.grey)
            }
            m.vaultNote?.let { Text(it, style = Brand.small, color = c.brass, modifier = Modifier.padding(top = 8.dp)) }
        }
        Spacer(Modifier.height(14.dp))
        m.loading?.let { Text(it, style = Brand.small, color = c.grey, modifier = Modifier.padding(bottom = 12.dp)) }
        m.asking?.let { AskingCard(it); Spacer(Modifier.height(12.dp)) }
        Messages(m, Modifier.padding(bottom = 12.dp))
        BrandButton(if (m.loading != null) "WORKING" else "BACK UP NOW", enabled = !m.busy) { m.vaultBackup() }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.weight(1f)) { BrandButton("RESTORE", filled = false, enabled = !m.busy) { m.vaultRestore() } }
            Box(Modifier.weight(1f)) { BrandButton("REFRESH", filled = false, enabled = !m.busy) { m.vaultCheck(quiet = false) } }
        }
        Text(
            "In VAULT mode, with its VAULT PIN in, the KEY backs up its passkeys and passwords through this phone. The KEY decides when a backup is due and asks for it; these buttons are for doing it now. The KEY signs the backup and checks a restore; this phone only carries it to the vault relay and sees ciphertext.",
            style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 16.dp, bottom = 28.dp),
        )
    }
}

fun dateText(unix: Long): String? =
    if (unix <= 0) null else SimpleDateFormat("d MMM yyyy", Locale.forLanguageTag("en-AU")).format(Date(unix * 1000))

@Composable
fun AccountPage(m: AppModel, r: Accounts.Row) {
    val c = Brand.c
    val e = r.login
    val h = e?.health
    var sure by remember(r.site, r.user) { mutableStateOf(false) }
    var editing by remember(r.site, r.user) { mutableStateOf(false) }
    var newWebsite by remember(r.site, r.user) { mutableStateOf("") }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp)) {
        Row(Modifier.padding(vertical = 14.dp)) {
            Text("Close", style = Brand.font(15, FontWeight.SemiBold), color = c.brass,
                modifier = Modifier.clip(RoundedCornerShape(50)).border(1.dp, c.line, RoundedCornerShape(50)).clickable { m.changing = false; m.open = null }.padding(horizontal = 18.dp, vertical = 12.dp))
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            SiteTile(r.site, 66.dp)
            Column {
                Text(r.site, style = Brand.font(24, FontWeight.Bold), color = c.ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (r.user.isNotEmpty()) Text(r.user, style = Brand.font(16), color = c.grey, maxLines = 1, overflow = TextOverflow.Ellipsis)
                e?.let { dateText(it.updated) }?.let { Text("Updated $it", style = Brand.small, color = c.faint) }
            }
        }
        Spacer(Modifier.height(18.dp))
        if (e != null && m.changing) { ChangePassword(m, e); return@Column }
        if (e != null && editing) {
            var site by remember(r.site, r.user) { mutableStateOf(e.site) }
            var user by remember(r.site, r.user) { mutableStateOf(e.user) }
            var note by remember(r.site, r.user) { mutableStateOf("") }
            SectionLabel("Edit", color = c.grey, modifier = Modifier.padding(top = 4.dp, bottom = 10.dp))
            Card {
                Field("Site", site, { site = it }, hint = "example.com")
                Spacer(Modifier.height(14.dp))
                Field("Username", user, { user = it }, hint = "you@example.com")
                Spacer(Modifier.height(14.dp))
                Field("Note", note, { note = it }, hint = "Leave blank to keep the current one")
            }
            // One way to change a password (firmware issue #133): its own page, which keeps the old one until the new one works.
            Text("To change this login's password, cancel this and choose Change password.", style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 12.dp))
            m.loading?.let { Text(it, style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 14.dp)) }
            m.asking?.let { Spacer(Modifier.height(14.dp)); AskingCard(it) }
            Messages(m, Modifier.padding(top = 14.dp))
            Spacer(Modifier.height(14.dp))
            BrandButton("SAVE THE CHANGE ON THE KEY", enabled = !m.busy && site.isNotBlank()) { m.editLogin(e, site, user, note) }
            Spacer(Modifier.height(10.dp))
            BrandButton("CANCEL", filled = false, enabled = !m.busy) { editing = false; m.made = "" }
            Spacer(Modifier.height(32.dp))
            return@Column
        }
        if (e != null) {
            BrandButton(if (m.busy) "ASKING THE KEY" else "SIGN IN ON THE SITE", enabled = !m.busy) { m.signIn(e) }
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Fact("Password", when (h?.strength) { 3 -> "Strong"; 2 -> "Fair"; 1 -> "Weak"; else -> "Not scored" }, h?.strength == 1, Modifier.weight(1f))
                Fact("Breaches", if (h == null || !h.checked) "Not checked" else if (h.breached) "Seen in one" else "None found", h?.breached == true, Modifier.weight(1f))
                Fact("Code", if (h?.hasCode == true) "Linked" else "None yet", false, Modifier.weight(1f))
            }
            if (h?.breached == true) {
                Text("Seen in a breach", style = Brand.font(15, FontWeight.SemiBold), color = c.danger, modifier = Modifier.padding(top = 14.dp))
                Text("This password appears in a known data breach. Change it on the site.", style = Brand.small, color = c.grey)
            } else if (h?.reused == true) {
                Text("Used on more than one site", style = Brand.font(15, FontWeight.SemiBold), color = c.brass, modifier = Modifier.padding(top = 14.dp))
                Text("If one site leaks it, the others are open too. Change it on the site.", style = Brand.small, color = c.grey)
            }
        }
        m.loading?.let { Text(it, style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 14.dp)) }
        m.asking?.let { Spacer(Modifier.height(14.dp)); AskingCard(it) }
        Messages(m, Modifier.padding(top = 14.dp))

        if (r.passkeys.isNotEmpty()) {
            SectionLabel("Passkeys", color = c.grey, modifier = Modifier.padding(top = 22.dp, bottom = 10.dp))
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
        }
        val also = e?.websites
        if (e != null && e.sited) {
            SectionLabel("Websites", color = c.grey, modifier = Modifier.padding(top = 22.dp, bottom = 10.dp))
            Card {
                Text(e.site, style = Brand.font(16), color = c.ink)
                if (also == null) Text("The KEY hasn't read this login's other websites since it was unlocked.", style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 6.dp))
                else for (w in also) {
                    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(w, style = Brand.font(16), color = c.ink, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("Remove", style = Brand.small, color = c.brass,
                            modifier = Modifier.clickable(enabled = !m.busy) { m.also(false, e, w) }.padding(start = 12.dp, top = 4.dp, bottom = 4.dp))
                    }
                }
                Spacer(Modifier.height(12.dp))
                Field("Add a website", newWebsite, { newWebsite = it }, hint = "another-name.com")
                Spacer(Modifier.height(10.dp))
                BrandButton("ADD ON THE KEY", filled = false, enabled = !m.busy && newWebsite.isNotBlank()) { m.also(true, e, newWebsite); newWebsite = "" }
                Text("One login covers all of these. Adding or removing a website holds ENTER on the KEY.", style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 10.dp))
            }
        }
        val old = e?.let { m.oldCopy(it) }
        if (old != null) {
            // The KEY kept the old password on a change: one tap to say the new one works.
            SectionLabel("Old password kept", modifier = Modifier.padding(top = 22.dp, bottom = 10.dp))
            Card {
                Text("You changed this password on the KEY. It kept the old one until you're sure the site took the new one.", style = Brand.body, color = c.ink)
                Spacer(Modifier.height(12.dp))
                BrandButton("NEW ONE WORKS", filled = false, enabled = !m.busy) { m.newOneWorks(old) }
            }
        }
        if (e != null) {
            SectionLabel("On the KEY", color = c.grey, modifier = Modifier.padding(top = 22.dp, bottom = 10.dp))
            Card(padding = 0.dp) {
                ListRow("Change password", "Type or paste a new one, or let the KEY make it") { m.error = null; m.notice = null; m.made = ""; m.changing = true }
                Hairline()
                ListRow("Edit this login", "Change the site, username or note") { editing = true; m.made = "" }
                Hairline()
                ListRow("Show this login on the KEY", "The KEY's screen shows the password") { m.showOnKey(e) }
                if (h?.hasCode == true) { Hairline(); ListRow("Copy the one-time code", "Cleared from the clipboard in 2 minutes") { m.copyCode(e) } }
                Hairline()
                if (!sure) ListRow("Delete from the KEY", danger = true) { sure = true }
                else ListRow("Tap again to delete, then hold ENTER on the KEY", "It can't be undone", danger = true) { sure = false; m.delete(e) }
            }
        } else {
            Text("This account signs in with a passkey only. Passkeys are made and used from the site's own sign-in page.", style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 16.dp))
        }
        Spacer(Modifier.height(32.dp))
    }
}

/** Under a password box: PASTE (from the phone's clipboard) and Show or Hide. */
@Composable
fun PasswordTools(m: AppModel, reveal: Boolean, pasted: Boolean, onReveal: () -> Unit, onPaste: (String) -> Unit) {
    val c = Brand.c
    Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("PASTE", style = Brand.font(14, FontWeight.SemiBold, 1.5), color = c.onBrass,
            modifier = Modifier.clip(RoundedCornerShape(50)).background(c.brassFill).clickable(enabled = !m.busy) {
                val t = m.clipboardText()
                if (t == null) { m.error = "Nothing to paste: the phone's clipboard has no text." } else { m.error = null; onPaste(t) }
            }.padding(horizontal = 18.dp, vertical = 11.dp))
        Text(if (reveal) "Hide" else "Show", style = Brand.font(14, FontWeight.SemiBold), color = c.brass,
            modifier = Modifier.clip(RoundedCornerShape(50)).border(1.dp, c.line, RoundedCornerShape(50)).clickable(onClick = onReveal).padding(horizontal = 16.dp, vertical = 10.dp))
    }
    if (pasted) Text("Pasted. Once the KEY has saved it, it is cleared from this phone's clipboard.", style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 8.dp))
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
    SectionLabel("Change password", color = c.grey, modifier = Modifier.padding(top = 4.dp, bottom = 10.dp))
    Card {
        Field("New password", pass, { pass = it; m.made = ""; pasted = false }, hint = "Type or paste the new password", password = true, reveal = reveal)
        PasswordTools(m, reveal, pasted, { reveal = !reveal }) { t -> pass = t; m.made = ""; pasted = true }
        Spacer(Modifier.height(12.dp))
        BrandButton("MAKE A NEW ONE ON THE KEY", filled = false, enabled = !m.busy) { m.makePassword() }
    }
    Spacer(Modifier.height(12.dp))
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.card).clickable(enabled = !m.busy) { keepOld = !keepOld }.padding(16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(Modifier.size(26.dp).clip(RoundedCornerShape(7.dp)).background(if (keepOld) c.brassFill else c.bg).border(1.5.dp, if (keepOld) c.brassFill else c.line, RoundedCornerShape(7.dp)), contentAlignment = Alignment.Center) {
            if (keepOld) Icon(Glyph.Check, c.onBrass, 16.dp)
        }
        Column(Modifier.weight(1f)) {
            Text("Keep the old password until the new one works", style = Brand.font(16, FontWeight.SemiBold), color = c.ink)
            Text("The KEY holds it as a spare copy. Tap NEW ONE WORKS on this login's page once the site has taken the new one.", style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 2.dp))
        }
    }
    Text("$bytes of 128 bytes the KEY holds for a password", style = Brand.small, color = if (bytes > 128) c.danger else c.faint, modifier = Modifier.padding(top = 10.dp))
    m.loading?.let { Text(it, style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 14.dp)) }
    m.asking?.let { Spacer(Modifier.height(14.dp)); AskingCard(it) }
    Messages(m, Modifier.padding(top = 14.dp))
    Spacer(Modifier.height(14.dp))
    BrandButton("CHANGE ON THE KEY", enabled = !m.busy && pass.isNotEmpty() && bytes <= 128) { m.changePassword(e, pass, keepOld, pasted) }
    Spacer(Modifier.height(10.dp))
    BrandButton("CANCEL", filled = false, enabled = !m.busy) { m.changing = false; m.made = "" }
    Text(
        "The KEY shows CHANGE ENTRY with this site and username, and saves the new password only when you hold ENTER there. BACK cancels and nothing changes. The password goes to the KEY over the app's locked channel and is not kept on this phone.",
        style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 14.dp, bottom = 32.dp),
    )
}

@Composable
fun Fact(label: String, value: String, bad: Boolean, modifier: Modifier = Modifier) {
    val c = Brand.c
    Column(modifier.clip(RoundedCornerShape(12.dp)).background(c.card).padding(horizontal = 12.dp, vertical = 12.dp)) {
        Text(label.uppercase(), style = Brand.font(10, FontWeight.SemiBold, 1.6), color = c.grey, maxLines = 1)
        Text(value, style = Brand.font(15, FontWeight.SemiBold), color = if (bad) c.danger else c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
    }
}

// ---- A new login, typed in the app and saved on the KEY

@Composable
fun AddPage(m: AppModel) {
    val c = Brand.c
    var site by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var pasted by remember { mutableStateOf(false) }
    var reveal by remember { mutableStateOf(false) }
    if (m.made.isNotEmpty() && pass != m.made) { pass = m.made; pasted = false; reveal = true }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp)) {
        Row(Modifier.padding(vertical = 14.dp)) {
            Text("Close", style = Brand.font(15, FontWeight.SemiBold), color = c.brass,
                modifier = Modifier.clip(RoundedCornerShape(50)).border(1.dp, c.line, RoundedCornerShape(50)).clickable { m.adding = false; m.made = "" }.padding(horizontal = 18.dp, vertical = 12.dp))
        }
        Text("New login", style = Brand.headline, color = c.ink)
        Text("Typed here, sent to your KEY over the locked channel, and saved when you hold ENTER on the KEY. The app keeps nothing.", style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 6.dp, bottom = 18.dp))
        Card {
            Field("Site", site, { site = it }, hint = "example.com")
            Spacer(Modifier.height(14.dp))
            Field("Username", user, { user = it }, hint = "you@example.com")
            Spacer(Modifier.height(14.dp))
            Field("Password", pass, { pass = it; m.made = ""; pasted = false }, hint = "Type or paste one, or let the KEY make it", password = true, reveal = reveal)
            PasswordTools(m, reveal, pasted, { reveal = !reveal }) { t -> pass = t; m.made = ""; pasted = true }
            Spacer(Modifier.height(12.dp))
            BrandButton("MAKE ONE ON THE KEY", filled = false, enabled = !m.busy) { m.makePassword() }
        }
        m.loading?.let { Text(it, style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 14.dp)) }
        m.asking?.let { Spacer(Modifier.height(14.dp)); AskingCard(it) }
        Messages(m, Modifier.padding(top = 14.dp))
        Spacer(Modifier.height(16.dp))
        BrandButton("SAVE ON THE KEY", enabled = !m.busy && site.isNotBlank() && pass.isNotEmpty()) { m.save(site, user, pass, pasted) }
        Spacer(Modifier.height(24.dp))
        SectionLabel("Or bring passwords in", color = c.grey)
        Spacer(Modifier.height(10.dp))
        BrandButton("IMPORT FROM A FILE", filled = false, enabled = !m.busy) { m.onPickImport() }
        Text("A CSV export from Bitwarden, 1Password, Apple Passwords, Chrome, Firefox or KeePassXC. The file is read on the phone; each login is sealed and saved on the KEY with one PIN.", style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 8.dp))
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
        Text("Import from ${plan.source}", style = Brand.headline, color = c.ink)
        val phase = m.importPhase
        when (phase) {
            null -> {
                Text("${plan.passwords} password${if (plan.passwords == 1) "" else "s"}" +
                    (if (plan.codes > 0) " and ${plan.codes} one-time code${if (plan.codes == 1) "" else "s"}" else "") +
                    " ready to send to the KEY.", style = Brand.body, color = c.ink, modifier = Modifier.padding(top = 10.dp))
                if (plan.cutNotes > 0) Text("${plan.cutNotes} note${if (plan.cutNotes == 1) " was" else "s were"} shortened to fit.", style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 4.dp))
                if (plan.skipped.isNotEmpty()) {
                    SectionLabel("Skipped (${plan.skipped.size})", color = c.grey, modifier = Modifier.padding(top = 18.dp, bottom = 8.dp))
                    Card {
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
