// SimpleParts.kt - the shared parts of the simpler Home and Bitcoin pages
// (the owner's design, 26 Dec 2026; firmware issue #164, sections 3 and 4).
// = App/Bitcoin/SimpleParts.swift in the iPhone app.
//
// The rule for every page: a title, the thing to do, one short line at most.
// Longer words sit behind an (i) (InfoSheet: up to three short points with an
// icon each) or a heading that opens (DropHeader).
//
// Wherever a Bitcoin page sends someone to the KEY it shows OnYourKey: one icon
// tile a menu step, in the KEY's own order, with the KEY's own row name under
// each. The steps and names come from KeyMenu (protocol, tested), never from a
// string written on the page. The icons are the KEY's own
// (favilla-key-firmware docs/brand/menu; scripts/make_menu_icons.py).
package io.favillakey.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.favillakey.protocol.KeyMenu

/** The first release leaves these out (firmware issue #149, the KEY's docs/PARKED_FEATURES.md). Parked, not
 *  deleted: one switch each, read wherever the feature is offered. = App/Parked.swift in the iPhone app. */
object Parked {
    /** The quantum vault. While false nothing offers a new vault; one already on the phone still shows and opens. */
    const val QUANTUM_VAULT = false
    /** Sign for other apps (the bunker). Its service has only ever been compiled, never run against a KEY, so the
     *  build people download does not offer it (firmware issue #174): the Settings section is not drawn and the
     *  service is not started. A debug build keeps it, with its bench note, until the bench has proved it. */
     *  30 Dec 2026 (firmware issue #181): a branch's test build (BuildConfig.BENCH, set by CI off main and off
     *  tags, version name ending "test") offers it too, marked TEST and off by default, so the owner can bench
     *  it with the signed build that keeps his pairing. Never a build from main. */
    val SIGN_FOR_OTHER_APPS: Boolean get() = BuildConfig.DEBUG || BuildConfig.BENCH
}

object Simple {
    /** The strip is a black card in both appearances, like the KEY's own screen. */
    val stripGround = Color(0xFF000000)
    val stripEdge = Color(0xFF3A3732)
    val stripTile = Color(0xFF1A1817)
    val stripLine = Color(0xFF2A2725)
    val stripGrey = Color(0xFFA8A29A)
    val stripInk = Color(0xFFF4F2EE)
    val brass = Color(0xFFC9A45C)
    val onBrass = Color(0xFF0E0D0C)
    /** A page's title. */
    val title = Brand.font(26, FontWeight.Bold)
}

/** An icon by the name the KEY's icon files have ("wallets", "sign"...). bitcoin, receive, key, keyshield and
 *  keyring are drawables the app already had. */
fun menuDrawable(name: String): Int = when (name) {
    "bitcoin" -> R.drawable.mode_bitcoin
    "receive" -> R.drawable.btc_receive
    "key" -> R.drawable.btc_key
    "keyshield" -> R.drawable.btc_key_shield
    "keyring" -> R.drawable.btc_key_ring
    "vault" -> R.drawable.btc_vault
    "sign" -> R.drawable.menu_sign
    // The KEY's own VAULT and Phones icons (firmware issue #168, docs/brand/menu).
    "phone" -> R.drawable.menu_phone
    "password" -> R.drawable.menu_password
    "code" -> R.drawable.menu_code
    "backup" -> R.drawable.menu_backup
    "bluetooth" -> R.drawable.menu_bluetooth
    "browser" -> R.drawable.menu_browser
    "user" -> R.drawable.menu_user
    "limit" -> R.drawable.menu_limit
    "wallets" -> R.drawable.menu_wallets
    "verify" -> R.drawable.menu_verify
    "scan" -> R.drawable.menu_scan
    "setup" -> R.drawable.menu_setup
    "eye" -> R.drawable.menu_eye
    "qr" -> R.drawable.menu_qr
    "cosigners" -> R.drawable.menu_cosigners
    "forget" -> R.drawable.menu_forget
    "usb" -> R.drawable.menu_usb
    "book" -> R.drawable.menu_book
    "trash" -> R.drawable.menu_trash
    "list" -> R.drawable.menu_list
    "lock" -> R.drawable.menu_lock
    "refresh" -> R.drawable.menu_refresh
    "server" -> R.drawable.menu_server
    "activity" -> R.drawable.menu_activity
    "dollar" -> R.drawable.menu_dollar
    "download" -> R.drawable.menu_download
    "copy" -> R.drawable.menu_copy
    "sliders" -> R.drawable.menu_sliders
    "bolt" -> R.drawable.menu_bolt
    "clock" -> R.drawable.menu_clock
    "search" -> R.drawable.menu_search
    // The Settings page (firmware issue #180).
    "out" -> R.drawable.menu_out
    "wifi" -> R.drawable.menu_wifi
    "wrench" -> R.drawable.menu_wrench
    "privacy" -> R.drawable.menu_privacy
    "grid" -> R.drawable.menu_grid
    "shield" -> R.drawable.menu_shield
    "checkcircle" -> R.drawable.menu_checkcircle
    "monitor" -> R.drawable.menu_monitor
    "right" -> R.drawable.menu_right
    "left" -> R.drawable.menu_left
    "down" -> R.drawable.menu_down
    "up" -> R.drawable.menu_up
    "alert" -> R.drawable.menu_alert
    "modevault" -> R.drawable.mode_vault
    "pencil" -> R.drawable.menu_pencil
    "enter" -> R.drawable.menu_enter
    "plus" -> R.drawable.menu_plus
    "pin" -> R.drawable.menu_pin
    "puzzle" -> R.drawable.menu_puzzle
    "cloud" -> R.drawable.menu_cloud
    "mic" -> R.drawable.menu_mic
    "globe" -> R.drawable.menu_globe
    "note" -> R.drawable.menu_note
    "restore" -> R.drawable.menu_restore
    "file" -> R.drawable.menu_file
    "image" -> R.drawable.menu_image
    "wand" -> R.drawable.menu_wand
    "paste" -> R.drawable.menu_paste
    "more" -> R.drawable.menu_more
    "gear" -> R.drawable.menu_gear
    "passkey" -> R.drawable.menu_passkey
    "hand" -> R.drawable.menu_hand
    "undo" -> R.drawable.menu_undo
    else -> R.drawable.menu_info
}

@Composable
fun MenuIcon(name: String, tint: Color, size: Dp = 26.dp, modifier: Modifier = Modifier) {
    androidx.compose.material3.Icon(painterResource(menuDrawable(name)), contentDescription = null, tint = tint, modifier = modifier.size(size))
}

/** "ON YOUR KEY": where to go on the KEY, as the KEY's own icons and row names. */
@Composable
fun OnYourKey(route: KeyMenu.Route, batch: String = "0 to 99", receive: Long = 0) =
    KeyStrip("ON YOUR KEY", KeyMenu.steps(route), KeyMenu.then(route, batch, receive), KeyMenu.spoken(route, batch, receive))

/** VAULT's strips (firmware issue #165): the page the KEY shows and the press it waits for. */
@Composable
fun OnYourKey(prompt: KeyMenu.Prompt, site: String = "") =
    KeyStrip(KeyMenu.label(prompt), KeyMenu.steps(prompt), KeyMenu.then(prompt, site), KeyMenu.spoken(prompt, site))

@Composable
private fun KeyStrip(label: String, steps: List<KeyMenu.Step>, then: String?, spoken: String) {
    val shape = RoundedCornerShape(16.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(Simple.stripGround).border(1.dp, Simple.stripEdge, shape)
            .padding(horizontal = 10.dp, vertical = 14.dp).clearAndSetSemantics { contentDescription = spoken },
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(label, style = Brand.font(13, FontWeight.SemiBold, 1.5), color = Simple.brass, modifier = Modifier.padding(start = 4.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
            steps.forEachIndexed { i, s ->
                if (i > 0) Box(Modifier.width(12.dp).height(52.dp), contentAlignment = Alignment.Center) { MenuIcon("right", Simple.stripGrey, 14.dp) }
                val last = i == steps.size - 1
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.size(52.dp).clip(RoundedCornerShape(13.dp)).background(if (last) Simple.brass else Simple.stripTile), contentAlignment = Alignment.Center) {
                        MenuIcon(s.icon, if (last) Simple.onBrass else Simple.brass, 26.dp)
                    }
                    Text(s.name, style = Brand.font(13, if (last) FontWeight.Bold else FontWeight.Normal), color = if (last) Simple.stripInk else Simple.stripGrey, textAlign = TextAlign.Center)
                }
            }
        }
        if (then != null) {
            Box(Modifier.fillMaxWidth().height(1.dp).background(Simple.stripLine))
            Text(
                buildAnnotatedString {
                    withStyle(SpanStyle(color = Simple.stripGrey)) { append("Then  ") }
                    withStyle(SpanStyle(color = Simple.stripInk, fontWeight = FontWeight.SemiBold)) { append(then) }
                },
                style = Brand.font(15), textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** What sits behind an (i): a title and up to three short points, an icon each. The words are the approved
 *  ones (docs/design/app-simpler on the firmware's app-design branch), with "phone" for "iPhone". */
enum class BtcInfo(val title: String, val points: List<Pair<String, String>>) {
    Private("Private", listOf(
        "list" to "This phone gets 100 addresses, to show your balance.",
        "lock" to "It gets no key. It cannot spend.",
        "refresh" to "Running low? Scan the next 100.")),
    Xpub("Xpub", listOf(
        "eye" to "This phone sees every address the wallet will ever have.",
        "lock" to "It cannot spend.",
        "monitor" to "The kind Sparrow uses.")),
    Multi("Multisig", listOf(
        "keyring" to "You choose how many KEYs must sign, like 2 of 3.",
        "shield" to "One lost or stolen KEY cannot spend alone.",
        "checkcircle" to "Each KEY is added once.")),
    Sign("Signing", listOf(
        "key" to "KEY asleep? Wake it, choose BITCOIN and enter your PIN.",
        "scan" to "Hold its camera to the code until it has read it all.",
        "eye" to "What the KEY shows is what you sign. If it differs from this phone, do not sign.")),
    Server("Public server", listOf(
        "search" to "It looks up your balance and history.",
        "eye" to "It can see which addresses are yours. Never a key.",
        "server" to "Your own server keeps that to yourself.")),
    Updates("Updates", listOf(
        "bolt" to "Payments show at once while Favilla is open.",
        "clock" to "Closed, the phone decides when to check. It can be hours.")),
    // VAULT (firmware issue #165)
    Score("Your score", listOf(
        "shield" to "Strong: long, used once, and in no known breach.",
        "passkey" to "A code or a passkey on a login lifts it.",
        "refresh" to "The breach check sends 5 characters of a hash. Never a password.")),
    Spare("The spare copy", listOf(
        "clock" to "The KEY keeps the old password in case the site refuses the new one.",
        "checkcircle" to "Signed in with the new one? Open the login and tap The new one works.",
        "undo" to "To go back, open the login and choose the old copy.")),
    Computer("On a computer", listOf(
        "puzzle" to "Open the Favilla button in your browser. It shows a code.",
        "scan" to "Scan it here. Both show the same six digits.",
        "enter" to "The KEY shows the site. ENTER there sends it.")),
    Pairing("Pairing a browser", listOf(
        "monitor" to "A paired browser is one you set up yourself.",
        "alert" to "A web page can draw a code that looks the same.",
        "hand" to "Not sure? Stop. Nothing is sent.")),
    Folder("Sealed folder", listOf(
        "lock" to "Files are kept encrypted on this phone. It holds no key.",
        "modevault" to "Your KEY opens the folder each time, in VAULT with its PIN in.",
        "clock" to "It locks when you leave, and after 5 minutes.")),
    Backup("Backup", listOf(
        "cloud" to "The KEY seals its passkeys and passwords and sends them through this phone.",
        "lock" to "This phone and the relay see only sealed data.",
        "restore" to "Restore puts a backup back on a KEY set up from the same words.")),
}

/** The (i) sheet: it rises from the foot of the page over a dimmed page. */
@Composable
fun InfoSheet(info: BtcInfo, onClose: () -> Unit) {
    val c = Brand.c
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().clickable(onClick = onClose), contentAlignment = Alignment.BottomCenter) {
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)).background(c.card)
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}.padding(start = 20.dp, end = 20.dp, top = 28.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(info.title, style = Brand.font(22, FontWeight.Bold), color = c.ink)
                for ((icon, text) in info.points) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        Box(Modifier.size(44.dp).clip(RoundedCornerShape(11.dp)).background(c.bg), contentAlignment = Alignment.Center) { MenuIcon(icon, c.brass, 22.dp) }
                        Text(text, style = Brand.font(16), color = c.ink, modifier = Modifier.weight(1f))
                    }
                }
                Spacer(Modifier.height(2.dp))
                BrandButton("GOT IT") { onClose() }
            }
        }
    }
}

/** The (i) at a page's top right, or at the end of a row. */
@Composable
fun InfoButton(label: String = "About this", onClick: () -> Unit) {
    Box(Modifier.size(48.dp).clip(RoundedCornerShape(24.dp)).clickable(onClick = onClick).semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
        MenuIcon("info", Brand.c.brass, 22.dp)
    }
}

/** The round button at a page's top left. */
@Composable
fun BackRound(label: String = "Back", onClick: () -> Unit) {
    RoundButton(label = label, onClick = onClick) { MenuIcon("left", Brand.c.brass, 20.dp) }
}

/** A whole page over whatever is on the screen (a scan, a step of sending). The phone's back button leaves it. */
@Composable
fun FullPage(onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val c = Brand.c
    Dialog(onDismissRequest = onBack, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        // A whole page, not a box over a dimmed one: no dimming, so the status bar keeps the page's colour.
        val view = androidx.compose.ui.platform.LocalView.current
        val dark = c.dark
        androidx.compose.runtime.LaunchedEffect(dark) {
            val w = (view.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window ?: return@LaunchedEffect
            w.setDimAmount(0f)
            // Dark icons on the light page, light on the dark one. Set again shortly after, since the dialog
            // sets its own bars as it arrives.
            repeat(3) {
                w.addFlags(android.view.WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
                androidx.core.view.WindowCompat.getInsetsController(w, w.decorView).apply { isAppearanceLightStatusBars = !dark; isAppearanceLightNavigationBars = !dark }
                kotlinx.coroutines.delay(250)
            }
        }
        Column(Modifier.fillMaxSize().background(c.bg), content = content)
    }
}

/** The bar of steps at the top of a guided page: [at] of [count], counted from 1. */
@Composable
fun StepBar(count: Int, at: Int) {
    val c = Brand.c
    Row(Modifier.fillMaxWidth().semantics { contentDescription = "Step $at of $count" }, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (i in 0 until count) Box(Modifier.weight(1f).height(4.dp).clip(RoundedCornerShape(2.dp)).background(if (i < at) c.brassFill else c.line))
    }
}

/** One row: an icon tile, a name, one short line, and an (i) or a chevron. */
@Composable
fun SimpleRow(
    icon: String, title: String, subtitle: String? = null, badge: String? = null, big: Boolean = true,
    info: (() -> Unit)? = null, infoLabel: String = "About this", onClick: () -> Unit,
) {
    val c = Brand.c
    val shape = RoundedCornerShape(16.dp)
    Row(Modifier.fillMaxWidth().clip(shape).background(c.card).border(1.dp, c.line, shape), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).heightIn(min = if (big) 76.dp else 56.dp).clickable(onClick = onClick).padding(if (big) 14.dp else 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(Modifier.size(if (big) 48.dp else 40.dp).clip(RoundedCornerShape(if (big) 12.dp else 10.dp)).background(c.bg), contentAlignment = Alignment.Center) {
                MenuIcon(icon, c.brass, if (big) 26.dp else 22.dp)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(title, style = Brand.font(17, FontWeight.SemiBold), color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    if (badge != null) Text(badge, style = Brand.font(13, FontWeight.SemiBold), color = c.onBrass,
                        modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(c.brassFill).padding(horizontal = 8.dp, vertical = 2.dp))
                }
                if (subtitle != null) Text(subtitle, style = Brand.font(14), color = c.grey, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (info == null) MenuIcon("right", c.grey, 18.dp, Modifier.padding(end = 4.dp))
        }
        if (info != null) Box(Modifier.padding(end = 2.dp)) { InfoButton(infoLabel, info) }
    }
}

/** A heading that opens: closed it is one row; what it holds is drawn under it by the page. */
@Composable
fun DropHeader(icon: String, title: String, open: Boolean, onClick: () -> Unit) {
    val c = Brand.c
    val shape = RoundedCornerShape(16.dp)
    Row(
        Modifier.fillMaxWidth().clip(shape).background(c.card).border(1.dp, c.line, shape).heightIn(min = 52.dp).clickable(onClick = onClick).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        MenuIcon(icon, c.brass, 22.dp)
        Text(title, style = Brand.font(17, FontWeight.SemiBold), color = c.ink, modifier = Modifier.weight(1f))
        MenuIcon(if (open) "up" else "down", c.grey, 18.dp)
    }
}

/** A small button with an icon and a word (Copy, Next, All). */
@Composable
fun ChipButton(icon: String, title: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val c = Brand.c
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier.clip(shape).background(c.card).border(1.dp, c.line, shape).heightIn(min = 48.dp).clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    ) {
        MenuIcon(icon, c.brass, 18.dp)
        Text(title, style = Brand.font(15, FontWeight.SemiBold), color = c.ink, maxLines = 1)
    }
}

/** The four corner marks over the camera. */
@Composable
fun CornerMarks(modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val arm = 36.dp.toPx(); val r = 8.dp.toPx(); val w = size.width; val h = size.height
        val p = Path()
        p.moveTo(0f, arm); p.lineTo(0f, r); p.quadraticTo(0f, 0f, r, 0f); p.lineTo(arm, 0f)
        p.moveTo(w - arm, 0f); p.lineTo(w - r, 0f); p.quadraticTo(w, 0f, w, r); p.lineTo(w, arm)
        p.moveTo(w, h - arm); p.lineTo(w, h - r); p.quadraticTo(w, h, w - r, h); p.lineTo(w - arm, h)
        p.moveTo(arm, h); p.lineTo(r, h); p.quadraticTo(0f, h, 0f, h - r); p.lineTo(0f, h - arm)
        drawPath(p, Simple.brass, style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round))
    }
}


/** The KEY's step as a page of its own (firmware issue #165): what the KEY shows, that the app is waiting,
 *  and the one line that stays in plain view. */
@Composable
fun KeyWait(prompt: KeyMenu.Prompt, site: String = "", asking: String? = null) {
    val c = Brand.c
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        OnYourKey(prompt, site)
        AskingCard(if (asking.isNullOrEmpty()) "Waiting for your KEY" else asking)
        Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            MenuIcon("eye", c.brass, 18.dp)
            Text("Nothing changes until you hold ENTER", style = Brand.font(15, FontWeight.SemiBold), color = c.ink)
        }
    }
}

/** A warning that stays in plain view: what is wrong, in a line. */
@Composable
fun WarnCard(title: String, text: String? = null) {
    val c = Brand.c
    val shape = RoundedCornerShape(16.dp)
    Row(Modifier.fillMaxWidth().clip(shape).background(c.card).border(1.dp, c.danger.copy(alpha = 0.5f), shape).padding(horizontal = 14.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        MenuIcon("alert", c.danger, 20.dp, Modifier.padding(top = 2.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = Brand.font(17, FontWeight.SemiBold), color = c.danger)
            if (text != null) Text(text, style = Brand.font(14), color = c.ink)
        }
    }
}

/** A sheet that rises from the foot of the page, for a short list of choices. */
@Composable
fun FootSheet(title: String, onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val c = Brand.c
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().clickable(onClick = onClose), contentAlignment = Alignment.BottomCenter) {
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)).background(c.card)
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}.padding(start = 20.dp, end = 20.dp, top = 28.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(title, style = Brand.font(22, FontWeight.Bold), color = c.ink, modifier = Modifier.padding(bottom = 8.dp))
                content()
            }
        }
    }
}
