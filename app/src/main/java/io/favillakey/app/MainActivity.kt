// MainActivity.kt - the app's shape: it opens on a home page of modes (VAULT,
// NOSTR, BITCOIN later). The owner picks the door; the KEY's mode marks where
// the KEY is, it does not pick the screen. The twin of App/AppShape.swift.
package io.favillakey.app

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.credentials.CredentialManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import android.view.ViewGroup
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import kotlinx.coroutines.launch
import io.favillakey.app.provider.FavillaCredentialService

class MainActivity : ComponentActivity() {
    private lateinit var model: AppModel
    private var afterPermission: (() -> Unit)? = null
    private lateinit var client: NostrClient
    private var pageColour by mutableStateOf<Color?>(null)
    private var fileAnswer: ValueCallback<Array<Uri>>? = null
    private val chooseFile = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        fileAnswer?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(r.resultCode, r.data))
        fileAnswer = null
    }
    private val pickImport = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        try {
            val text = contentResolver.openInputStream(uri)?.use { String(it.readBytes(), Charsets.UTF_8) } ?: ""
            model.loadImportCsv(text, uri)
        } catch (e: Exception) {
            model.importNote = "That file couldn't be read."
        }
    }
    private val pickFolderFiles = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (!uris.isNullOrEmpty()) model.sealFolderFiles(uris)
    }
    private val askBluetooth = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { got ->
        val next = afterPermission
        afterPermission = null
        if (got.values.all { it }) next?.invoke() else { model.error = BleLink.NOT_ALLOWED; model.pairError = BleLink.NOT_ALLOWED }
    }
    private var afterMic: (() -> Unit)? = null
    private val askMic = registerForActivityResult(ActivityResultContracts.RequestPermission()) { got ->
        val next = afterMic
        afterMic = null
        if (got) next?.invoke() else model.error = "The microphone isn't allowed. Turn it on for Favilla in the phone's settings to use voice sign-in."
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        Demo.mode = if (BuildConfig.DEBUG) intent.getStringExtra("demo") else null
        if (Demo.mode?.startsWith("x-") == true) {
            // A sample run of the sign-in sheet (it is not exported, so it is opened from here).
            startActivity(Intent(this, io.favillakey.app.provider.SheetActivity::class.java).putExtra("demo", Demo.mode))
            finish()
            return
        }
        model = AppModel(applicationContext)
        model.withBluetooth = { then ->
            if (BleLink.allowed(this)) then() else {
                afterPermission = then
                askBluetooth.launch(arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT))
            }
        }
        model.onPickImport = {
            try { pickImport.launch(arrayOf("text/csv", "text/comma-separated-values", "text/plain", "*/*")) }
            catch (e: Exception) { model.importNote = "No file picker on the phone." }
        }
        // "From another app" (firmware issue #177): Android's own picker of password apps, then the hand-over.
        model.onImportFromApp = {
            if (!model.importAsking) {
                model.importAsking = true; model.importNote = null
                model.scope.launch {
                    val a = ImportFromApp.ask(this@MainActivity)
                    model.importAsking = false
                    when (a) {
                        is ImportFromApp.Answer.Got -> model.loadImportCxf(a.json)
                        is ImportFromApp.Answer.Failed -> model.importNote = a.why
                        ImportFromApp.Answer.Cancelled -> { }
                    }
                }
            }
        }
        model.onPickFolderFiles = {
            // The picker is another activity, so ours stops: the folder stays open behind it for a short while
            // (firmware issue #166: it used to lock, and the picked files were dropped without a word).
            model.folder.hold()
            try { pickFolderFiles.launch(arrayOf("*/*")) }
            catch (e: Exception) { model.folder.release(); model.folder.failed("No file picker on the phone.") }
        }
        model.onShareFiles = { uris ->
            if (uris.isNotEmpty()) {
                val send = if (uris.size == 1) Intent(Intent.ACTION_SEND).apply {
                    type = contentResolver.getType(uris[0]) ?: "application/octet-stream"
                    putExtra(Intent.EXTRA_STREAM, uris[0])
                } else Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                    type = "*/*"
                    putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
                }
                send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                model.folder.hold()      // the share sheet is in front: the folder stays open behind it for a short while
                try { startActivity(Intent.createChooser(send, "Share")) } catch (e: Exception) { model.folder.release(); model.folder.failed("Nothing on the phone can open this file.") }
            }
        }
        model.withMic = { then ->
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED) then()
            else { afterMic = then; askMic.launch(Manifest.permission.RECORD_AUDIO) }
        }
        client = NostrClient(this)
        client.onPageColour = { pageColour = Color(it) }
        client.onOpenSettings = { model.go(Screen.Settings) }
        client.onOpenModes = { model.go(Screen.Home) }
        client.onChooseFile = { cb, intent ->
            fileAnswer?.onReceiveValue(null)
            fileAnswer = cb
            try { chooseFile.launch(intent) } catch (e: Exception) { fileAnswer = null; cb.onReceiveValue(null) }
        }
        model.onRouteChanged = {
            model.scope.launch { NostrLink.close(); client.reload(); client.pushRoute() }
        }
        setContent {
            FavillaTheme {
                val strip = if (model.screen == Screen.Nostr) pageColour ?: Brand.c.bg else Brand.c.bg
                Box(Modifier.fillMaxSize().background(strip).safeDrawingPadding()) {
                    // The browser link's page is over whatever is on screen: a link from the
                    // phone's camera can arrive on any page (firmware issue #144).
                    if (model.linkShown) BrowserLinkScreen(model) else when (model.screen) {
                        Screen.Home -> if (model.switchTo != 0) SwitchScreen(model) else HomeScreen(model)
                        Screen.Pair -> PairScreen(model)
                        Screen.Vault -> VaultScreen(model)
                        Screen.Nostr -> NostrScreen(model, client)
                        Screen.Bitcoin -> BitcoinScreen(model)
                        Screen.Settings -> SettingsScreen(model, providerOn = providerOn(), openProviderSettings = ::openProviderSettings)
                    }
                }
                // Asking to turn AutoFill on: the last page of pairing, and from the VAULT row (firmware issue #176).
                if (model.autofillAsk) AutoFillAsk(onClose = { model.autofillAsk = false; if (model.screen == Screen.Pair) model.go(Screen.Vault) })
                val inBitcoin = model.screen == Screen.Bitcoin && (BitcoinStore.open != null || BitcoinStore.adding || BitcoinStore.infoFor != null)
                BackHandler(enabled = model.screen != Screen.Home || model.switchTo != 0 || model.open != null || model.adding || model.folderShown || model.backupShown || model.linkShown || model.browsersShown || inBitcoin) {
                    when {
                        model.switchTo != 0 -> model.switchTo = 0
                        model.folderShown -> model.closeFolder()
                        model.backupShown -> model.backupShown = false
                        model.browsersShown -> model.browsersShown = false
                        model.linkShown -> model.closeLink()
                        model.changing -> model.changing = false
                        model.open != null && model.loginSub != null -> model.loginSub = null
                        model.open != null -> { model.open = null; model.loginSub = null }
                        model.adding -> model.adding = false
                        model.screen == Screen.Bitcoin && BitcoinStore.infoFor != null -> BitcoinStore.infoFor = null
                        model.screen == Screen.Bitcoin && BitcoinStore.open != null -> BitcoinStore.open = null
                        model.screen == Screen.Bitcoin && BitcoinStore.adding -> BitcoinStore.adding = false
                        else -> model.go(Screen.Home)
                    }
                }
            }
        }
        handleShare(intent)
        handleLink(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (::model.isInitialized) { handleShare(intent); handleLink(intent) }
    }

    /** https://favillakey.io/link/#... from the phone's camera or any app (firmware issue #144). Any web page
     *  can open such a link, so it gets the same checks as a scan. It holds the site and the username: it is
     *  never logged, and the intent is dropped once read so it is not read again when the app is brought back. */
    private fun handleLink(intent: Intent?) {
        if (intent?.action != Intent.ACTION_VIEW || intent.data == null) return
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        val text = intent.dataString
        setIntent(Intent(this, MainActivity::class.java))
        model.linkFromOutside(text)
    }

    private fun handleShare(intent: Intent?) {
        // Debug builds only: the sealed folder's own test (scripts/folder_test.sh, firmware issue #166).
        if (BuildConfig.DEBUG) intent?.getStringExtra("foldertest")?.let { step -> setIntent(Intent(this, MainActivity::class.java)); FolderTest.step(model, step); return }
        val uris: List<android.net.Uri> = when (intent?.action) {
            Intent.ACTION_SEND -> listOfNotNull(
                if (android.os.Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, android.net.Uri::class.java)
                else @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_STREAM))
            Intent.ACTION_SEND_MULTIPLE -> (
                if (android.os.Build.VERSION.SDK_INT >= 33) intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, android.net.Uri::class.java)
                else @Suppress("DEPRECATION") intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)) ?: emptyList()
            else -> return
        }
        // Read once: bringing the app back must not seal the same files again.
        setIntent(Intent(this, MainActivity::class.java))
        model.onShared(uris)
    }

    private var inFront = false
    override fun onStart() { super.onStart(); inFront = true }

    /** Whether AutoFill is on is read from the phone each time the app comes to the front, never remembered. */
    override fun onResume() { super.onResume(); AutoFillState.refresh(this) }

    override fun onStop() {
        super.onStop()
        if (::model.isInitialized) {
            model.stopSearch()
            inFront = false
            // Behind Favilla's own picker or share sheet the folder stays open, for a short while: if the app is
            // still out of sight when that is up, it locks. Any other way of leaving locks it at once.
            if (model.folder.held) {
                val wait = model.folder.holdLeft
                model.scope.launch { kotlinx.coroutines.delay(wait); if (!inFront && !model.folder.held) model.folder.lock() }
            } else model.folder.lock()
            // Out of sight: the client's Bluetooth link is let go; its next call dials again.
            model.scope.launch { NostrLink.close() }
        }
    }

    override fun onDestroy() {
        if (::client.isInitialized) client.destroy()
        super.onDestroy()
    }

    /** Whether the owner has turned Favilla on under the phone's Passwords, passkeys and accounts. */
    private fun providerOn(): Boolean = try {
        getSystemService(CredentialManager::class.java)?.isEnabledCredentialProviderService(ComponentName(this, FavillaCredentialService::class.java)) == true
    } catch (e: Exception) {
        false
    }

    private fun openProviderSettings() {
        try {
            startActivity(Intent(Settings.ACTION_CREDENTIAL_PROVIDER, Uri.parse("package:$packageName")))
        } catch (e: Exception) {
            try { startActivity(Intent(Settings.ACTION_SETTINGS)) } catch (e2: Exception) { }
        }
    }
}

// ---- Home

@Composable
fun TopBar(left: @Composable () -> Unit = { Spacer(Modifier.size(48.dp)) }, right: @Composable () -> Unit = { Spacer(Modifier.size(48.dp)) }, mark: Int = 24, word: Int = 16) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        left()
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { Lockup(mark, word) }
        right()
    }
}

@Composable
fun HomeScreen(m: AppModel) {
    val c = Brand.c
    // The simpler page (26 Dec 2026, firmware issue #164): one line under each mode, and the KEY's own card at
    // the foot, where its state is said.
    Column(Modifier.fillMaxSize()) {
        TopBar(left = { RoundButton(label = "Settings", onClick = { m.go(Screen.Settings) }) { Icon(Glyph.Settings, c.brass) } })
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Where to?", style = Simple.title, color = c.ink, modifier = Modifier.padding(top = 6.dp, bottom = 4.dp))
            val inVault = m.paired && (m.life == 1 || m.life == 2)
            val inNostr = m.paired && m.life == 3
            ModeRow(R.drawable.mode_vault, "VAULT", "Passwords and passkeys", inVault) { m.openDoor(2) }
            ModeRow(R.drawable.mode_nostr, "NOSTR", "Notes and messages", inNostr) { m.openDoor(3) }
            ModeRow(R.drawable.mode_bitcoin, "BITCOIN", "Watch here, sign on the KEY", false) { m.go(Screen.Bitcoin) }
            Spacer(Modifier.height(8.dp))
        }
        Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {

            // The KEY's own card, as the approved picture: its state in one line, and one thing to do.
            val shape = RoundedCornerShape(16.dp)
            Column(Modifier.fillMaxWidth().clip(shape).background(c.card).border(1.dp, c.line, shape).padding(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Box(Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)).background(c.bg), contentAlignment = Alignment.Center) { MenuIcon("key", c.brass, 22.dp) }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("Your KEY", style = Brand.font(17, FontWeight.SemiBold), color = c.ink)
                        Text(
                            if (!m.paired) "Not paired yet" else if (m.life in 1..4) "Paired. In " + shortLife(m.life) else "Paired. Not found yet",
                            style = Brand.font(14), color = c.grey, maxLines = 1,
                        )
                    }
                    val word = if (!m.paired) "Pair" else if (m.loading != null) "Looking" else "Find"
                    Text(word, style = Brand.font(15, FontWeight.SemiBold), color = if (m.busy && m.paired) c.grey else c.brass,
                        modifier = Modifier.clip(RoundedCornerShape(12.dp)).clickable(enabled = !m.paired || !m.busy) { if (m.paired) m.findMyKey() else m.openPairing() }.padding(horizontal = 14.dp, vertical = 12.dp))
                }
                Messages(m, Modifier.padding(start = 8.dp, end = 8.dp, top = 8.dp))
            }
            // The privacy policy, reachable with no KEY paired (firmware issue #157).
            Text("Privacy policy", style = Brand.small, color = c.grey, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline,
                modifier = Modifier.fillMaxWidth().clickable { m.openPrivacy() }.padding(vertical = 14.dp))
        }
    }
}

/** One mode: its mark, its name and one line. A brass edge where the KEY is; the words are on the KEY's card. */
@Composable
private fun ModeRow(icon: Int, title: String, line: String, here: Boolean, onClick: () -> Unit) {
    val c = Brand.c
    val shape = RoundedCornerShape(16.dp)
    Row(
        Modifier.fillMaxWidth().clip(shape).background(c.card).border(1.dp, if (here) c.brass else c.line, shape)
            .heightIn(min = 104.dp).clickable(onClick = onClick).padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        androidx.compose.material3.Icon(androidx.compose.ui.res.painterResource(icon), contentDescription = null, tint = c.ink, modifier = Modifier.size(44.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = Brand.font(19, FontWeight.Bold, 2.0), color = c.ink)
            Text(line, style = Brand.font(15), color = c.grey, maxLines = 1)
        }
        MenuIcon("right", c.grey, 18.dp)
    }
}

fun shortLife(l: Int): String = when (l) { 1 -> "VAULT mode, locked"; 2 -> "VAULT mode"; 3 -> "NOSTR mode"; else -> "another mode" }

/** The hand-over page: open a door the KEY isn't in. Nothing to do on the phone;
 *  it moves on by itself once the KEY is switched. Mirrors the iPhone SwitchPage. */
@Composable
fun SwitchScreen(m: AppModel) {
    val c = Brand.c
    val target = m.switchTo
    val name = if (target == 2) "VAULT" else "NOSTR"
    // Advance as soon as the KEY reports the target mode, and keep checking.
    LaunchedEffect(target, m.life) {
        val here = (target == 2 && (m.life == 1 || m.life == 2)) || (target == 3 && m.life == 3)
        if (here) { m.finishSwitch(); return@LaunchedEffect }
        while (true) { kotlinx.coroutines.delay(4000); m.peekLife() }
    }
    val steps = if (target == 2)
        listOf("Restart the KEY", "Choose VAULT", "Enter the VAULT PIN and leave it on its home screen")
    else if (Store.nostrRoute == "wifi")
        listOf("Restart the KEY", "Choose NOSTR and enter the NOSTR PIN")
    else
        listOf("Restart the KEY", "Choose NOSTR and enter the NOSTR PIN", "If it isn't on Bluetooth: Settings > Network > Change mode > Bluetooth")
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp)) {
        Text("Switch your KEY to $name", style = Brand.headline, color = c.ink)
        Text("The KEY opens one mode at a time, each behind its own PIN. Nothing to do on the phone: this page moves on by itself.",
            style = Brand.body, color = c.grey, modifier = Modifier.padding(top = 8.dp, bottom = 18.dp))
        Card {
            Text("ON THE KEY", style = Brand.label, color = c.brass)
            Spacer(Modifier.height(12.dp))
            steps.forEachIndexed { i, s ->
                Row(Modifier.padding(top = if (i == 0) 0.dp else 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("${i + 1}", style = Brand.font(13, FontWeight.Bold), color = if (i == 0) c.onBrass else c.ink,
                        modifier = Modifier.size(26.dp).clip(androidx.compose.foundation.shape.CircleShape).background(if (i == 0) c.brass else c.card).wrapContentSize(Alignment.Center))
                    Text(s, style = Brand.body, color = c.ink)
                }
            }
        }
        Spacer(Modifier.height(18.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            androidx.compose.material3.CircularProgressIndicator(color = c.brass, strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
            Column {
                Text("Waiting for the KEY in $name mode", style = Brand.font(15, FontWeight.SemiBold), color = c.ink)
                Text(if (!m.paired) "Pair your KEY first." else if (m.life in 1..4) "It says " + shortLife(m.life) + "." else "KEY not found yet.", style = Brand.small, color = c.grey)
            }
        }
        Spacer(Modifier.height(20.dp))
        BrandButton("HOME", filled = false) { m.switchTo = 0 }
        Spacer(Modifier.height(24.dp))
    }
}

/** The outcome of the last job, as a sentence; with a way to pair again when that is what it needs. */
@Composable
fun Messages(m: AppModel, modifier: Modifier = Modifier) {
    val c = Brand.c
    val e = m.error
    val n = m.notice
    if (e == null && n == null) return
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (e != null) Text(e, style = Brand.small, color = c.danger)
        if (e != null && m.needsPairing) BrandButton("PAIR AGAIN", filled = false) { m.openPairing() }
        if (n != null) Text(n, style = Brand.small, color = c.grey)
    }
}

@Composable
fun ModeCard(icon: Int, title: String, tag: String?, here: Boolean, text: String, later: Boolean = false, onClick: () -> Unit) {
    val c = Brand.c
    val shape = RoundedCornerShape(18.dp)
    val line = c.line
    Row(
        Modifier.fillMaxWidth().clip(shape)
            .background(if (later) Color.Transparent else c.card)
            .then(
                if (later) Modifier.drawBehind {
                    drawRoundRect(line, cornerRadius = CornerRadius(18.dp.toPx()), style = Stroke(1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx()))))
                } else Modifier.border(if (here) 1.5.dp else 1.dp, if (here) c.brass else c.line, shape)
            )
            .clickable(enabled = !later, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 22.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        Box(Modifier.size(50.dp), contentAlignment = Alignment.Center) {
            androidx.compose.material3.Icon(painterResource(icon), contentDescription = null, tint = if (later) c.grey else c.ink, modifier = Modifier.fillMaxSize())
        }
        Column(Modifier.weight(1f).alpha(if (later) 0.75f else 1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = Brand.font(19, FontWeight.Bold, 2.2), color = if (later) c.grey else c.ink, modifier = Modifier.weight(1f))
                if (tag != null) {
                    if (here) Pill(tag, Tone.Brass) else Text(tag, style = Brand.font(11, FontWeight.SemiBold, 1.8), color = c.grey)
                }
            }
            Text(text, style = Brand.body, color = c.grey, modifier = Modifier.padding(top = 8.dp))
        }
    }
}

// ---- NOSTR: the KEY's own client in a web view

@Composable
fun NostrScreen(m: AppModel, client: NostrClient) {
    val c = Brand.c
    val wv = if (m.demo == "nostr-off") null else client.start()
    if (wv == null) {
        Column(Modifier.fillMaxSize().background(c.bg)) {
            TopBar(left = { RoundButton(label = "Home", onClick = { m.go(Screen.Home) }) { Icon(Glyph.Close, c.brass, 18.dp) } })
            Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("The Nostr client can't start", style = Brand.headline, color = c.ink)
                Text(client.problem ?: "The client is missing from this copy of the app. Install Favilla again.", style = Brand.body, color = c.grey)
                BrandButton("BACK TO HOME", filled = false) { m.go(Screen.Home) }
            }
        }
        return
    }
    AndroidView(
        factory = { (wv.parent as? ViewGroup)?.removeView(wv); wv },
        update = { client.pushRoute() },
        modifier = Modifier.fillMaxSize(),
    )
}

// ---- Settings

@Composable
fun SettingsScreen(m: AppModel, providerOn: Boolean, openProviderSettings: () -> Unit) {
    val c = Brand.c
    // Sample runs "settings-...-end" show the foot of the page.
    val scroll = rememberScrollState(if (m.demo?.endsWith("-end") == true) Int.MAX_VALUE else 0)
    Column(Modifier.fillMaxSize().verticalScroll(scroll)) {
        TopBar(right = {
            Text("Done", style = Brand.font(15, FontWeight.SemiBold), color = c.brass,
                modifier = Modifier.clip(RoundedCornerShape(50)).border(1.dp, c.line, RoundedCornerShape(50)).clickable { m.go(Screen.Home) }.padding(horizontal = 16.dp, vertical = 12.dp))
        })
        Column(Modifier.padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SectionLabel("Your KEY", Modifier.padding(top = 14.dp))
            Card {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Check the link to your KEY", style = Brand.font(17, FontWeight.SemiBold), color = c.ink, modifier = Modifier.weight(1f))
                    Text(if (m.paired) "Paired" else "Not paired", style = Brand.small, color = if (m.paired) c.brass else c.grey)
                }
                Spacer(Modifier.height(14.dp))
                if (m.paired) BrandButton(if (m.loading != null) "LOOKING" else "FIND MY KEY", filled = false, enabled = !m.busy) { m.findMyKey() }
                else BrandButton("PAIR THE APP") { m.openPairing() }
                Messages(m, Modifier.padding(top = 12.dp))
                Text(
                    "Passwords, passkeys, one-time codes and the account list go over the app's own locked channel. Other apps on this phone can't ask the KEY for anything.",
                    style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 14.dp),
                )
                if (m.paired) Text("Forget the app's pairing", style = Brand.font(15), color = c.danger, modifier = Modifier.padding(top = 18.dp).clickable { m.forgetPairing() })
            }
            SectionLabel("Sign-ins in other apps", Modifier.padding(top = 10.dp))
            Card {
                val ctx = androidx.compose.ui.platform.LocalContext.current
                val on = try { ctx.getSystemService(android.view.autofill.AutofillManager::class.java)?.hasEnabledAutofillServices() == true } catch (e: Exception) { false }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Fill passwords and passkeys", style = Brand.font(17, FontWeight.SemiBold), color = c.ink, modifier = Modifier.weight(1f))
                    Text(if (on) "On" else "Off", style = Brand.small, color = if (on) c.brass else c.grey)
                }
                Text(
                    "Choose Favilla KEY as this phone's service for passwords, passkeys and autofill. A sign-in box then offers Favilla KEY, and a press on the KEY fills it. In Chrome, also turn on Settings > Autofill services > Autofill using another service.",
                    style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 10.dp, bottom = 14.dp),
                )
                BrandButton(if (on) "OPEN THE PHONE'S SETTING" else "CHOOSE FAVILLA KEY", filled = !on) {
                    try {
                        ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_REQUEST_SET_AUTOFILL_SERVICE, android.net.Uri.parse("package:" + ctx.packageName)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                    } catch (e: Exception) {
                        try { ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_SETTINGS).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e2: Exception) { }
                    }
                }
            }
            SectionLabel("Mode", Modifier.padding(top = 10.dp))
            Card(padding = 0.dp) {
                ListRow("Home", "Choose VAULT or NOSTR") { m.go(Screen.Home) }
                Hairline()
                ListRow("Go to NOSTR", if (m.life == 1 || m.life == 2) "Your KEY is in VAULT mode now" else "Notes, messages and secure chat") { m.openDoor(3) }
                Hairline()
                ListRow("Go to VAULT", if (m.life == 3) "Your KEY is in NOSTR mode now" else "Accounts on your KEY") { m.openDoor(2) }
            }
            SectionLabel("Nostr client", Modifier.padding(top = 10.dp))
            Card {
                Text("How this phone reaches the KEY", style = Brand.font(16, FontWeight.SemiBold), color = c.ink)
                Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip("Bluetooth", null, m.route == "bluetooth") { m.chooseRoute("bluetooth") }
                    FilterChip("Wi-Fi", null, m.route == "wifi") { m.chooseRoute("wifi") }
                }
                Text(
                    if (m.route == "bluetooth") "The KEY in its NOSTR Bluetooth mode (on the KEY: Settings > Network > Change mode > Bluetooth), over the app's locked channel. The app must be paired."
                    else "The KEY in its NOSTR mode on the same Wi-Fi as this phone. Connect in the client, or enter the KEY's address here.",
                    style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 10.dp),
                )
                if (m.route == "wifi") {
                    Spacer(Modifier.height(12.dp))
                    Field("KEY address", m.wifiHost, { m.changeWifi(it) }, hint = "192.168.1.20")
                } else {
                    Text("Link: " + NostrLink.state, style = Brand.small, color = c.brass, modifier = Modifier.padding(top = 8.dp))
                }
            }
            if (Parked.SIGN_FOR_OTHER_APPS) SectionLabel("Sign for other apps", Modifier.padding(top = 10.dp))
            if (Parked.SIGN_FOR_OTHER_APPS) Card {
                val bunkerCtx = androidx.compose.ui.platform.LocalContext.current
                var bunker by remember { mutableStateOf(Store.bunkerOn) }
                Text("The bunker (NIP-46)", style = Brand.font(16, FontWeight.SemiBold), color = c.ink)
                Text(
                    "Other Nostr apps can ask your KEY to sign, through a relay. This phone carries the request to the KEY, which approves and signs in its NOSTR door; the phone never holds your Nostr key. It runs as a background service and holds the KEY's Bluetooth link while it is on.",
                    style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 10.dp, bottom = 14.dp),
                )
                BrandButton(if (bunker) "TURN OFF" else "TURN ON", filled = !bunker) {
                    if (bunker) { BunkerService.stop(bunkerCtx); bunker = false }
                    else { BunkerService.start(bunkerCtx); bunker = true }
                }
                Text(if (bunker) "On. Keep the KEY in NOSTR Bluetooth mode and nearby." else "Off.", style = Brand.small, color = c.brass, modifier = Modifier.padding(top = 10.dp))
                Text("Not run against a KEY yet. The KEY's Bluetooth wake nudge and background push aren't wired, so it serves requests while the app has been open.", style = Brand.small, color = c.faint, modifier = Modifier.padding(top = 8.dp))
            }
            SectionLabel("Vault backup", Modifier.padding(top = 10.dp))
            Card(padding = 0.dp) {
                // Firmware issue #131: one row that says where it went, and goes there.
                ListRow("Vault backup", "Backup and restore are in VAULT mode") { m.openBackup() }
            }
            SectionLabel("Passwords and passkeys", Modifier.padding(top = 10.dp))
            Card(padding = 0.dp) {
                ListRow(
                    if (providerOn) "Favilla is on for sign-ins" else "Turn on Favilla for sign-ins",
                    "Phone Settings > Passwords, passkeys and accounts > Favilla KEY",
                    onClick = openProviderSettings,
                )
            }
            SectionLabel("Diagnostics", Modifier.padding(top = 10.dp))
            Card {
                Text("Bluetooth log", style = Brand.font(16, FontWeight.SemiBold), color = c.ink)
                val lines = synchronized(KeyClient.logLines) { KeyClient.logLines.toList().takeLast(14) }
                Text(if (lines.isEmpty()) "Nothing yet. The log holds timings and statuses, never a password." else lines.joinToString("\n"),
                    style = Brand.font(12), color = c.grey, modifier = Modifier.padding(top = 8.dp))
            }
            SectionLabel("About", Modifier.padding(top = 10.dp))
            Card(padding = 0.dp) {
                ListRow("Privacy policy", AppModel.PRIVACY_SHOWN) { m.openPrivacy() }
            }
            Text("Favilla for Android ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", style = Brand.small, color = c.faint, modifier = Modifier.padding(vertical = 18.dp))
        }
    }
}
