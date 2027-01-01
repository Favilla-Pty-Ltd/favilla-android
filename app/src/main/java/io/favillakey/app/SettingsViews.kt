// SettingsViews.kt - the simpler Settings (30 Dec 2026, firmware issue #180) = the iPhone app's
// ThisPhoneView and the pages under it in App/SettingsPages.swift. The picture is the firmware branch
// bitcoin-menus, docs/design/app-settings.
//
// One screen: the KEY card, then PASSWORDS, NOSTR and HELP, one line a setting with its state at the
// right. The same page whichever mode it was opened from. Every explanation is on the setting's own page.
// A state the app does not know is left blank, never guessed. A row this app does not have is left out
// (Connect apps and Ring for calls).
package io.favillakey.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.favillakey.protocol.KeyMenu
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val S = KeyMenu.Settings

/** One setting on one line: the KEY's own icon, the name, its state at the right. */
@Composable
fun SetRow(icon: String, title: String, state: String? = null, brass: Boolean = false, out: Boolean = false, onClick: () -> Unit) {
    val c = Brand.c
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp).semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        MenuIcon(icon, c.brass, 22.dp)
        Text(title, style = Brand.font(17), color = c.ink, modifier = Modifier.weight(1f))
        if (!state.isNullOrEmpty()) Text(state, style = Brand.font(16, if (brass) FontWeight.SemiBold else FontWeight.Normal), color = if (brass) c.brass else c.grey, maxLines = 1, overflow = TextOverflow.Ellipsis)
        MenuIcon(if (out) "out" else "right", c.faint, 16.dp)
    }
}

@Composable
fun SetGroup(title: String?, content: @Composable ColumnScope.() -> Unit) {
    val c = Brand.c
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (title != null) Text(title, style = Brand.label, color = c.brass, modifier = Modifier.padding(start = 4.dp).semantics { heading() })
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.card), content = content)
    }
}

@Composable
fun SetLine() { Box(Modifier.fillMaxWidth().padding(start = 52.dp).height(1.dp).background(Brand.c.line.copy(alpha = 0.6f))) }

/** The KEY at the top: its mark, its name, and whether it is paired. */
@Composable
private fun KeyCardRow(paired: Boolean, onClick: (() -> Unit)?) {
    val c = Brand.c
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.card).then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .heightIn(min = 76.dp).padding(horizontal = 16.dp, vertical = 12.dp).semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        EmberMark(40.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(if (paired) S.KEY_NAME else S.NO_KEY, style = Brand.font(19, FontWeight.SemiBold), color = c.ink)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(if (paired) c.ink else c.grey))
                Text(if (paired) S.PAIRED else S.NO_KEY_LINE, style = Brand.font(15), color = c.grey)
            }
        }
        if (paired && onClick != null) MenuIcon("right", c.faint, 16.dp)
    }
}

/** A page under Settings: the way back, its title, its content. */
@Composable
private fun SubPage(m: AppModel, title: String, content: @Composable ColumnScope.() -> Unit) {
    val c = Brand.c
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button) { m.settingsBack() }.padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                MenuIcon("left", c.brass, 18.dp)
                Text(if (m.settingsSub == "log") S.TROUBLESHOOTING else S.TITLE, style = Brand.font(17), color = c.brass)
            }
        }
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(title, style = Brand.font(22, FontWeight.Bold), color = c.ink, modifier = Modifier.semantics { heading() })
            content()
        }
    }
}

@Composable
fun SettingsScreen(m: AppModel) {
    when (m.settingsSub) {
        "key" -> { YourKeyPage(m); return }
        "autofill" -> { AutoFillSettingsPage(m); return }
        "connection" -> { ConnectionPage(m); return }
        "trouble" -> { TroubleshootingPage(m); return }
        "log" -> { LogPage(m); return }
    }
    val c = Brand.c
    val sample = m.demo
    val newOwner = sample == "settings-new"
    val a = AutoFillState
    val autofillOn: Boolean? = if (sample != null) !newOwner else if (!a.read) null else !a.off
    val backup: String? = if (sample != null) (if (newOwner) S.NEVER else "28 Dec") else m.vaultInfo?.let { i ->
        if (i.lastBackup <= 0) S.NEVER else SimpleDateFormat("d MMM", Locale.forLanguageTag("en-AU")).format(Date(i.lastBackup * 1000))
    }
    val computers = if (sample != null) (if (newOwner) 0 else 2) else BrowserStore.browsers.size
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(top = 14.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(S.TITLE, style = Brand.font(26, FontWeight.Bold), color = c.ink, modifier = Modifier.weight(1f).semantics { heading() })
            Box(Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button) { m.go(Screen.Home) }, contentAlignment = Alignment.Center) {
                Text(S.DONE, style = Brand.font(17, FontWeight.SemiBold), color = c.brass)
            }
        }
        if (m.paired) KeyCardRow(true) { m.error = null; m.notice = null; m.settingsSub = "key" }
        else {
            KeyCardRow(false, null)
            BrandButton(S.PAIR) { m.openPairing() }
        }
        SetGroup(S.PASSWORDS) {
            SetRow("password", S.AUTOFILL, autofillOn?.let { if (it) S.ON else S.TURN_ON }, brass = autofillOn == false) { m.settingsSub = "autofill" }
            SetLine()
            SetRow("backup", S.BACKUP, backup) { m.openBackup() }
            SetLine()
            SetRow("browser", S.COMPUTERS, S.computers(computers)) { m.go(Screen.Vault); m.browsersShown = true }
        }
        SetGroup(S.NOSTR) {
            SetRow(if (m.route == "bluetooth") "bluetooth" else "wifi", S.CONNECTION, if (m.route == "bluetooth") KeyMenu.Connection.BLUETOOTH else KeyMenu.Connection.WIFI) { m.settingsSub = "connection" }
        }
        SetGroup(S.HELP) {
            SetRow("book", S.GUIDE, out = true) { m.openGuide() }
            SetLine()
            SetRow("wrench", S.TROUBLESHOOTING) { m.settingsSub = "trouble" }
            SetLine()
            SetRow("privacy", S.PRIVACY, out = true) { m.openPrivacy() }
        }
        Text("Favilla ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", style = Brand.font(13), color = c.faint, modifier = Modifier.fillMaxWidth().wrapContentWidth(Alignment.CenterHorizontally))
    }
}

/** Settings > the KEY card: find it, switch mode, forget it (asked twice). */
@Composable
private fun YourKeyPage(m: AppModel) {
    val c = Brand.c
    var asked by remember { mutableStateOf(false) }
    var armed by remember { mutableStateOf(false) }
    SubPage(m, S.YOUR_KEY) {
        KeyCardRow(m.paired, null)
        if (!m.paired) { BrandButton(S.PAIR) { m.openPairing() }; Messages(m) } else {
            SetGroup(null) {
                SetRow("search", S.FIND, if (m.loading != null) "Looking" else null) { if (!m.busy) m.findMyKey() }
                SetLine()
                SetRow("grid", S.SWITCH_MODE, when (m.life) { 1, 2 -> "VAULT"; 3 -> "NOSTR"; else -> null }) { m.go(Screen.Home) }
            }
            Messages(m)
            Text(S.LOCKED_LINK, style = Brand.small, color = c.grey, modifier = Modifier.padding(horizontal = 4.dp))
            if (asked && !armed) {
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.card).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(S.FORGET_ASK, style = Brand.font(17, FontWeight.SemiBold), color = c.ink)
                    Text(S.FORGET_ASK_LINE, style = Brand.small, color = c.grey)
                    BrandButton(S.FORGET.uppercase(), filled = false) { armed = true }
                    Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button) { asked = false }, contentAlignment = Alignment.Center) {
                        Text("Cancel", style = Brand.font(15, FontWeight.SemiBold), color = c.grey)
                    }
                }
            } else {
                Box(Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(RoundedCornerShape(16.dp)).background(c.card).clickable(role = Role.Button) {
                    if (armed) { armed = false; asked = false; if (m.demo == null) m.forgetPairing() } else asked = true
                }, contentAlignment = Alignment.Center) {
                    Text(if (armed) S.FORGET_AGAIN else S.FORGET, style = Brand.font(17, if (armed) FontWeight.SemiBold else FontWeight.Normal), color = if (armed) c.danger else c.brass)
                }
            }
            Text(S.FORGET_LINE, style = Brand.small, color = c.grey, modifier = Modifier.padding(horizontal = 4.dp))
        }
    }
}

/** Settings > AutoFill: the three things on this phone, each with its state and the phone's own page. One row in Settings. */
@Composable
private fun AutoFillSettingsPage(m: AppModel) {
    val c = Brand.c
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val a = AutoFillState
    val items = KeyMenu.AutoFill.items(true)
    SubPage(m, S.AUTOFILL) {
        Text(KeyMenu.AutoFill.LINE, style = Brand.font(16), color = c.grey, modifier = Modifier.padding(horizontal = 4.dp))
        SetGroup(null) {
            SetRow("password", items[0].first, if (!a.read) null else if (a.passwords) S.ON else S.TURN_ON, brass = a.read && !a.passwords, out = true) { a.turnOn(ctx, 0) }
            SetLine()
            SetRow("passkey", items[1].first, if (!a.read) null else if (a.passkeys) S.ON else S.TURN_ON, brass = a.read && !a.passkeys, out = true) { a.turnOn(ctx, 1) }
            if (a.chromeThere || m.demo != null) {
                SetLine()
                // Chrome says its state only sometimes: blank when it does not.
                SetRow("browser", items[2].first, a.chromeOn?.let { if (it) S.ON else S.TURN_ON }, brass = a.chromeOn == false, out = true) { a.turnOn(ctx, 2) }
            }
        }
        Text("Each row opens the phone's own page for it. In Chrome it is: " + items[2].second + ".", style = Brand.small, color = c.grey, modifier = Modifier.padding(horizontal = 4.dp))
    }
}

/** Settings > Connection: how this phone reaches the KEY for NOSTR. Bluetooth unless the owner chose Wi-Fi. */
@Composable
private fun ConnectionPage(m: AppModel) {
    val c = Brand.c
    SubPage(m, S.CONNECTION) {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.card).padding(16.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(KeyMenu.Connection.BLUETOOTH, null, m.route == "bluetooth") { m.chooseRoute("bluetooth") }
                FilterChip(KeyMenu.Connection.WIFI, null, m.route == "wifi") { m.chooseRoute("wifi") }
            }
            Text(
                if (m.route == "bluetooth") "The KEY in its NOSTR Bluetooth mode (on the KEY: Settings > Network > Change mode > Bluetooth), over the app's locked link. The KEY must be paired."
                else "The KEY in its NOSTR mode on the same Wi-Fi as this phone. Connect in the client, or enter the KEY's address here.",
                style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 12.dp),
            )
            if (m.route == "wifi") {
                Spacer(Modifier.height(12.dp))
                Field("KEY address", m.wifiHost, { m.changeWifi(it) }, hint = "192.168.1.20")
            } else {
                Text("Link: " + NostrLink.state, style = Brand.small, color = c.brass, modifier = Modifier.padding(top = 8.dp))
            }
        }
        // A debug build or a branch's test build only (Parked.SIGN_FOR_OTHER_APPS): never on a page a buyer sees.
        if (Parked.SIGN_FOR_OTHER_APPS) SignForOtherApps(m)
    }
}

/** Sign for other apps, as a TEST: apps on this phone (NIP-55, firmware issue #181) and apps elsewhere through
 *  relays (the bunker service). Both off until the owner turns them on. */
@Composable
private fun SignForOtherApps(m: AppModel) {
    val c = Brand.c
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var on by remember { mutableStateOf(Signer.on || m.demo == "settings-signer") }
    var apps by remember { mutableStateOf(if (m.demo != null) Demo.signerApps() else Signer.apps()) }
    var note by remember { mutableStateOf<String?>(null) }
    var sure by remember { mutableStateOf<String?>(null) }
    var bunker by remember { mutableStateOf(Store.bunkerOn) }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.card).padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Sign for other apps", style = Brand.font(16, FontWeight.SemiBold), color = c.ink, modifier = Modifier.weight(1f))
            Pill("TEST", Tone.Warn)
        }
        Text("Other Nostr apps on this phone (Amethyst, Primal) can sign in with Favilla. Your KEY signs; this phone only carries the request, and never holds your Nostr key. Each new app needs ALLOW here and ENTER on the KEY.",
            style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 10.dp, bottom = 14.dp))
        BrandButton(if (on) "TURN OFF" else "TURN ON", filled = !on) { Signer.setOn(ctx, !on); on = Signer.on; note = null }
        Text(if (on) "On. In the other app, choose to sign in with a signer app and pick Favilla. Keep the KEY in NOSTR over Bluetooth, PIN in." else "Off. Other apps cannot see Favilla as a signer.",
            style = Brand.small, color = c.brass, modifier = Modifier.padding(top = 10.dp))
        if (on) {
            Text("An app on another device, or one with a \"Sign in with Favilla\" button, shows a code. Scan it here.", style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 16.dp, bottom = 10.dp))
            BrandButton("SCAN AN APP'S CODE", filled = false) { SignInRun.openScan() }
        }
        if (apps.isNotEmpty()) {
            Text("ALLOWED APPS", style = Brand.font(12, FontWeight.SemiBold, 1.2), color = c.grey, modifier = Modifier.padding(top = 18.dp, bottom = 4.dp))
            for (a in apps) {
                Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(a.name.ifEmpty { a.pkg }, style = Brand.font(16, FontWeight.SemiBold), color = c.ink, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        Text(a.pkg, style = Brand.small, color = c.grey, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    }
                    Text(if (sure == a.pkg) "Tap again to remove" else "Remove", style = Brand.font(14, FontWeight.SemiBold), color = c.danger,
                        modifier = Modifier.clickable {
                            if (sure != a.pkg) sure = a.pkg else {
                                sure = null; note = "Removing"
                                scope.launch { note = Signer.remove(ctx, a); apps = Signer.apps() }
                            }
                        }.padding(8.dp))
                }
            }
        }
        note?.let { Text(it, style = Brand.small, color = c.ink, modifier = Modifier.padding(top = 10.dp)) }
        Text("A test. Signs in, signs events, and encrypts and reads messages, each by your KEY's own signing mode. Private zaps are not built.", style = Brand.small, color = c.faint, modifier = Modifier.padding(top = 12.dp))
    }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.card).padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Apps elsewhere, through relays", style = Brand.font(16, FontWeight.SemiBold), color = c.ink, modifier = Modifier.weight(1f))
            Pill("TEST", Tone.Warn)
        }
        Text("For an app on another device that has a bunker link from your KEY (NIP-46). While this is on, the phone listens on the KEY's relays and carries each request to the KEY.",
            style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 10.dp, bottom = 14.dp))
        BrandButton(if (bunker) "TURN OFF" else "TURN ON", filled = !bunker) {
            if (bunker) { BunkerService.stop(ctx); bunker = false } else { BunkerService.start(ctx); bunker = true }
        }
        Text(if (bunker) "On. Keep the KEY in NOSTR over Bluetooth and nearby." else "Off.", style = Brand.small, color = c.brass, modifier = Modifier.padding(top = 10.dp))
        if (bunker || m.demo == "settings-link") MakeLink(m)
        Text("A test. It serves requests while Favilla has been opened, and Android stops it after six hours in a day.", style = Brand.small, color = c.faint, modifier = Modifier.padding(top = 12.dp))
    }
}

/** Settings > Troubleshooting: every log in one place, one tap to copy them all, and the way to support. */
@Composable
private fun TroubleshootingPage(m: AppModel) {
    val c = Brand.c
    var copied by remember { mutableStateOf(false) }
    var noMail by remember { mutableStateOf(false) }
    LaunchedEffect(copied) { if (copied) { kotlinx.coroutines.delay(2000); copied = false } }
    SubPage(m, S.TROUBLESHOOTING) {
        Text(S.TROUBLE_LINE, style = Brand.font(16), color = c.grey, modifier = Modifier.padding(horizontal = 4.dp))
        SetGroup(S.LOGS) {
            SetRow("bluetooth", S.BLUETOOTH_LOG) { m.settingsSub = "log" }
        }
        BrandButton(if (copied) S.COPIED else S.COPY_ALL) { if (m.demo == null) m.copyAllLogs(); copied = true }
        BrandButton(S.EMAIL, filled = false) { if (m.demo == null) noMail = !m.emailSupport() }
        Text(if (noMail) "No mail app is set up on this phone. Write to ${S.SUPPORT}." else S.EMAIL_LINE, style = Brand.small, color = c.grey, modifier = Modifier.padding(horizontal = 4.dp))
    }
}

@Composable
private fun LogPage(m: AppModel) {
    val c = Brand.c
    SubPage(m, S.BLUETOOTH_LOG) {
        val lines = synchronized(KeyClient.logLines) { KeyClient.logLines.toList() }
        Text("What the app's links to the KEY did, and what each sign-in box said of itself. Timings and statuses, never a password.", style = Brand.small, color = c.grey, modifier = Modifier.padding(horizontal = 4.dp))
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.card).padding(14.dp)) {
            Text(if (lines.isEmpty()) "Nothing yet." else lines.joinToString("\n"), style = Brand.font(12), color = c.ink)
        }
    }
}

/** A sign-in link for another Nostr app, made here and copied (firmware issue #189): for a box Favilla's
 *  Autofill row does not show under. The link is held in this page's memory until COPY and never stored. */
@Composable
private fun MakeLink(m: AppModel) {
    val c = Brand.c
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val words = io.favillakey.protocol.BunkerLink.Words
    var name by remember { mutableStateOf(if (m.demo == "settings-link") "Amethyst" else "") }
    var line by remember { mutableStateOf<String?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    var link by remember { mutableStateOf<String?>(if (m.demo == "settings-link") "" else null) }
    var heard by remember { mutableStateOf(true) }
    var copied by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(top = 16.dp)) {
        Text(words.ROW, style = Brand.font(15, FontWeight.SemiBold), color = c.ink)
        Text(words.COPY_WHY, style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 6.dp, bottom = 10.dp))
        val held = link
        if (held != null) {
            if (!heard) Text(words.openFirstWhy("phone"), style = Brand.small, color = c.ink, modifier = Modifier.padding(bottom = 10.dp))
            BrandButton(if (copied) "COPIED" else words.COPY) { if (held.isNotEmpty()) m.copyLink(held); copied = true }
            Text(words.WHAT_IT_IS, style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 10.dp))
            Text("Done", style = Brand.font(15), color = c.brass, modifier = Modifier.clickable { link = null; copied = false; name = "" }.padding(vertical = 10.dp))
        } else {
            Text(words.NAME_ASK, style = Brand.small, color = c.grey)
            androidx.compose.foundation.text.BasicTextField(name, { name = it.take(40) }, singleLine = true, enabled = line == null,
                textStyle = Brand.font(18, FontWeight.SemiBold).copy(color = c.ink), cursorBrush = androidx.compose.ui.graphics.SolidColor(c.brass),
                modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp).clip(RoundedCornerShape(12.dp)).background(c.bg).padding(14.dp))
            val working = line
            if (working != null) Text(working, style = Brand.font(15, FontWeight.SemiBold), color = c.ink, modifier = Modifier.padding(vertical = 8.dp))
            else BrandButton(words.MAKE, filled = false) {
                failure = null; line = words.CONNECTING
                scope.launch {
                    try {
                        val made = io.favillakey.app.BunkerLinkWork.make(ctx, name) { line = it }
                        heard = made.heard; link = made.url
                    } catch (e: io.favillakey.protocol.KeyFailure) { failure = e.text }
                    catch (e: Exception) { failure = "Something went wrong (${e.javaClass.simpleName})." }
                    line = null
                }
            }
            failure?.let { Text(it, style = Brand.small, color = c.danger, modifier = Modifier.padding(top = 8.dp)) }
        }
    }
}
