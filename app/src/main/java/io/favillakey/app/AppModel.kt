// AppModel.kt - what the screens show and the jobs they start. One model for
// the app; the KEY is asked through KeyClient, or not at all in a sample run.
package io.favillakey.app

import android.bluetooth.le.ScanCallback
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toArgb
import io.favillakey.protocol.Accounts
import io.favillakey.protocol.AppChannel
import io.favillakey.protocol.KeyChannel
import io.favillakey.protocol.KeyFailure
import io.favillakey.protocol.KeyMenu
import io.favillakey.protocol.VaultCourier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope

enum class Screen { Home, Pair, Vault, Nostr, Bitcoin, Settings }

class FoundKey(val found: BleLink.Companion.Found?, val name: String, val rssi: Int) {
    val address: String get() = found?.device?.address ?: name
    val signal: String get() = if (rssi > -62) "Strong signal" else if (rssi > -78) "Good signal" else "Weak signal: bring the KEY closer"
}

class AppModel(private val ctx: Context) {
    companion object {
        const val PRIVACY_URL = "https://favillakey.io/privacy/"
        const val PRIVACY_SHOWN = "favillakey.io/privacy"
    }
    /** For the pieces that run beside the model (the browser link). */
    val appContext: Context get() = ctx.applicationContext ?: ctx
    init { VaultRelay.appContext = ctx.applicationContext ?: ctx }
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val demo: String? get() = Demo.mode

    var screen by mutableStateOf(Screen.Home)
    var paired by mutableStateOf(false)
    var life by mutableStateOf(0)

    // The Accounts page
    var entries by mutableStateOf<List<AppChannel.ListEntry>>(emptyList())
    var loaded by mutableStateOf(false)
    var loading by mutableStateOf<String?>(null)        // "Reading the list from your KEY"
    var error by mutableStateOf<String?>(null)
    var needsPairing by mutableStateOf(false)
    var dup by mutableStateOf<AppChannel.DupCount?>(null)
    var asking by mutableStateOf<String?>(null)         // the KEY is waiting for the owner: what to do on it
    var notice by mutableStateOf<String?>(null)
    var filter by mutableStateOf(0)                     // 0 all, 1 needs attention, 2 has a code
    var open by mutableStateOf<Accounts.Row?>(null)
    var adding by mutableStateOf(false)
    var made by mutableStateOf("")                      // a password the KEY made for the Add form; never stored
    private var job: Job? = null

    // The Nostr client's route
    var route by mutableStateOf("bluetooth")
    var wifiHost by mutableStateOf("")
    var onRouteChanged: () -> Unit = {}
    fun chooseRoute(r: String) { if (r == route) return; Store.nostrRoute = r; route = r; onRouteChanged() }
    fun changeWifi(h: String) { wifiHost = h; Store.wifiHost = h }

    // The pairing page
    val found = mutableStateListOf<FoundKey>()
    var pairStep by mutableStateOf<String?>(null)
    var pairCode by mutableStateOf<String?>(null)
    var pairError by mutableStateOf<String?>(null)
    var pairDone by mutableStateOf(false)
    /** The page that asks to turn AutoFill on is up (firmware issue #176): after pairing, or from the VAULT row. */
    var autofillAsk by mutableStateOf(false)
    /** The owner put the VAULT row away for good. */
    var autofillPutAway by mutableStateOf(false)
    fun putAutofillAway() { autofillPutAway = true; Store.autofillPutAway = true }
    private var scan: ScanCallback? = null

    /** Set by the activity: asks for the Bluetooth permission, then runs the block if it was given. */
    var withBluetooth: ((() -> Unit) -> Unit) = { it() }

    /** Set by the activity: asks for the microphone permission, then runs the block if it was given. */
    var withMic: ((() -> Unit) -> Unit) = { it() }

    /** Set by the activity: opens a file picker for a CSV export. */
    var onPickImport: (() -> Unit) = {}
    /** "From another app": MainActivity starts Android's Credential Transfer (it needs the activity). */
    var onImportFromApp: (() -> Unit) = {}

    /** Set by the activity: opens a file picker for files to seal into the folder. */
    var onPickFolderFiles: (() -> Unit) = {}
    /** Set by the activity: hands a plain export copy to the share sheet. */
    var onShareFiles: ((List<android.net.Uri>) -> Unit) = {}

    // The sealed folder
    val folder = FolderStore(ctx)
    var folderShown by mutableStateOf(false)

    /** A login's page is showing Change password (firmware issue #133). Declared before init: a sample run sets it. */
    var changing by mutableStateOf(false)
    /** The page under a login's page that is open (firmware issue #167): "change", "code", "websites", "edit", or null. */
    var loginSub by mutableStateOf<String?>(null)
    /** The page under Settings that is up (firmware issue #180): null the Settings page itself, else
     *  "key", "autofill", "connection", "trouble" or "log" (under "trouble"). */
    var settingsSub by mutableStateOf<String?>(null)
    fun settingsBack() { error = null; notice = null; settingsSub = if (settingsSub == "log") "trouble" else null }
    fun openGuide() = openSite(io.favillakey.protocol.KeyMenu.Settings.GUIDE_URL)
    /** Every log in one text. This app keeps one: timings and statuses, never a password or a message. */
    fun allLogs(): String {
        val lines = synchronized(KeyClient.logLines) { KeyClient.logLines.toList() }
        return "Favilla ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}), Android ${android.os.Build.VERSION.RELEASE}\n\n== " +
            io.favillakey.protocol.KeyMenu.Settings.BLUETOOTH_LOG + " ==\n" + (if (lines.isEmpty()) "(nothing yet)" else lines.joinToString("\n"))
    }
    fun copyAllLogs() = copy(allLogs())
    /** The mail to support: the address, a subject and the app's version. The logs are not in it. False: no mail app. */
    fun emailSupport(): Boolean = try {
        val S = io.favillakey.protocol.KeyMenu.Settings
        val i = android.content.Intent(android.content.Intent.ACTION_SENDTO, android.net.Uri.parse("mailto:")).apply {
            putExtra(android.content.Intent.EXTRA_EMAIL, arrayOf(S.SUPPORT))
            putExtra(android.content.Intent.EXTRA_SUBJECT, S.EMAIL_SUBJECT)
            putExtra(android.content.Intent.EXTRA_TEXT, "\n\nFavilla ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}), Android ${android.os.Build.VERSION.RELEASE}")
            addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        ctx.startActivity(i); true
    } catch (e: Exception) { false }
    var opening by mutableStateOf(false)

    // The browser link (firmware issue #136, 21 Dec 2026): sign up, change a password or sign in on a computer
    var linkShown by mutableStateOf(false)
    var linkJob by mutableStateOf<BrowserLinkJob?>(null)
    var linkRefused by mutableStateOf<String?>(null)
    var browsersShown by mutableStateOf(false)

    /** A page-by-page session is told it is over (`end`) when its page is left; the others just close. */
    private fun endJob() { linkJob?.let { if (it.paged) it.stop() else it.close() }; linkJob = null }
    /** The link page was opened from outside the app (the phone's camera): when it finishes, the app steps back
     *  to where the owner came from. */
    var linkOutside = false
    fun openLink() { error = null; notice = null; endJob(); linkRefused = null; browsersShown = false; linkOutside = false; linkShown = true }
    /** A link came from outside while a run was going: the run is kept and the page says so. */
    var linkKept by mutableStateOf(false)
    fun closeLink() {
        val ran = linkJob != null
        endJob(); linkRefused = null; linkShown = false; linkKept = false; linkOutside = false
        // A login may have been made or changed on the KEY: read the list now in VAULT, else at its next opening.
        if (ran && demo == null && paired) { if (screen == Screen.Vault) refresh() else loaded = false }
    }

    /** A browser link opened from outside the app: the phone's camera, or any app or web page (firmware issue
     *  #144). The same page and the same checks as a scan, on whatever page the app is showing. A run that is
     *  already going is kept. The link is never logged. */
    fun linkFromOutside(text: String?) {
        if (demo != null) return
        if (linkJob != null) { linkKept = true; return }
        KeyClient.log("browser link: a link from outside the app")
        error = null; notice = null; linkRefused = null; browsersShown = false; linkKept = false
        linkOutside = !linkShown         // a link page the owner opened in the app stays the app's
        linkShown = true
        linkScanned(text)
    }
    fun linkAgain() { endJob(); linkRefused = null }

    /** A code the camera read on the browser link's scanner. Nothing is asked of the KEY for a QR that is refused. */
    fun linkScanned(text: String?) {
        if (text == null) { linkRefused = BrowserLinkJob.words("not a link QR"); return }
        val f = try { io.favillakey.protocol.BrowserLink.readQr(text.trim(), System.currentTimeMillis() / 1000) } catch (e: io.favillakey.protocol.BrowserLink.Refused) {
            KeyClient.log("browser link: a QR was refused (${e.why})")
            linkRefused = BrowserLinkJob.words(e.why); return
        }
        if (!paired) { linkRefused = "This phone is not paired with your KEY yet. Pair it first, then make a new QR in the browser."; return }
        val j = try { BrowserLinkJob(ctx, scope, f, io.favillakey.protocol.BrowserLink.trust(f, BrowserStore.browsers)) } catch (e: Exception) {
            linkRefused = BrowserLinkJob.words("error"); return
        }
        linkJob = j
        withBluetooth { j.start() }
    }

    // The vault backup (firmware issue #131, 19 Dec 2026): VAULT mode only
    var backupShown by mutableStateOf(false)
    var vaultInfo by mutableStateOf<AppChannel.VaultInfo?>(null)
    var vaultNote by mutableStateOf<String?>(null)      // why the KEY gave no backup state
    private var lastAsk = 0
    private var lastAskAt = 0L
    /** Files that could not be sealed yet (no folder, or one with no way in while locked): sealed after the next open. */
    var pendingShares by mutableStateOf<List<android.net.Uri>>(emptyList())

    // Import
    var importPlan by mutableStateOf<io.favillakey.protocol.VaultImport.Plan?>(null)
    var importPhase by mutableStateOf<ImportPhase?>(null)
    // Bringing passwords over (firmware issue #177).
    /** The page that offers the two ways is up. */
    var importStart by mutableStateOf(false)
    /** What the last try said, on that page. */
    var importNote by mutableStateOf<String?>(null)
    /** Android's picker is up. */
    var importAsking by mutableStateOf(false)
    /** The export file the plan came from, so its deletion can be offered; null for a direct hand-over. */
    var importFile by mutableStateOf<android.net.Uri?>(null)
    /** What became of the file: null not asked, true deleted, false Android would not. */
    var importFileGone by mutableStateOf<Boolean?>(null)
    /** What the hand-over had that does not come across. */
    var importOther by mutableStateOf(0)
    /** The owner said "Not now" to the offer on an empty vault. */
    var importOfferPutAway by mutableStateOf(false)
    fun putImportOfferAway() { importOfferPutAway = true; Store.importOfferPutAway = true }
    fun openImport() { error = null; notice = null; importNote = null; importStart = true }
    private var importStop: String? = null

    init {
        Store.init(ctx)
        autofillPutAway = Store.autofillPutAway
        importOfferPutAway = Store.importOfferPutAway
        ImportFromApp.clean(ctx)
        // A build that does not offer Sign for other apps never leaves its service on from an earlier build.
        if (!Parked.SIGN_FOR_OTHER_APPS && Store.bunkerOn) try { BunkerService.stop(ctx) } catch (e: Exception) { Store.bunkerOn = false }
        Signer.settle(ctx)
        BrowserStore.load(ctx)
        route = Store.nostrRoute; wifiHost = Store.wifiHost
        if (demo != null) Demo.apply(this) else { paired = Store.isPaired; life = Store.lastLife }
    }

    val page: Accounts.Page get() = Accounts.page(entries)
    val busy: Boolean get() = loading != null || asking != null

    // ---- one job on the KEY at a time, with its outcome as a sentence

    private fun run(what: String?, work: suspend (KeyChannel, AppChannel.Hello) -> Unit) {
        if (job?.isActive == true) return
        if (demo != null) { notice = "Sample data: no KEY is asked."; return }
        withBluetooth {
            job = scope.launch {
                loading = what; error = null; notice = null; needsPairing = false
                courierRan = false
                try {
                    KeyClient.session(ctx) { ch, hello ->
                        life = hello.life
                        work(ch, hello)
                        vaultAsks(ch, hello)
                    }
                } catch (e: NotPaired) {
                    error = e.text; needsPairing = true
                } catch (e: KeyFailure) {
                    error = e.text
                } catch (e: Exception) {
                    error = "Something went wrong talking to the KEY (${e.javaClass.simpleName})."
                    KeyClient.log("failure: $e")
                } finally {
                    loading = null; asking = null
                    paired = Store.isPaired; life = if (Store.lastLife != 0) Store.lastLife else life
                }
            }
        }
    }

    private fun vaultOnly(hello: AppChannel.Hello) {
        if (hello.life == 1) throw KeyFailure("Your KEY is locked. Enter the VAULT PIN on the KEY, then try again.")
        if (!hello.isVault) throw KeyFailure("Your KEY is in ${AppChannel.lifeName(hello.life)}. Accounts need its VAULT side: restart the KEY and choose VAULT.")
    }

    fun findMyKey() = run("Looking for your KEY") { _, hello ->
        notice = "Your KEY answered. It is in ${AppChannel.lifeName(hello.life)}" + (if (hello.drop.isNotEmpty()) ", firmware ${hello.drop}." else ".")
    }

    fun refresh() = run("Reading the list from your KEY") { ch, hello ->
        vaultOnly(hello)
        readList(ch)
    }

    private suspend fun readList(ch: KeyChannel) {
        entries = ch.list { have, total -> loading = "Reading the list from your KEY ($have of $total)" }
        loaded = true
        dup = try { ch.dupCount() } catch (e: KeyFailure) { null }     // a KEY before 11hl has no tidy
        open?.let { o -> open = Accounts.page(entries).let { p -> (p.logins + p.passkeyOnly).firstOrNull { it.site == o.site && it.user == o.user } } }
    }

    private suspend fun onKey(ch: KeyChannel, prompt: String, cmd: Int, body: ByteArray, ack: (Int) -> String): AppChannel.PwResult =
        KeyClient.onKey(ch, cmd, body, ack) { loading = null; asking = prompt }

    fun showOnKey(e: AppChannel.ListEntry) = run("Asking the KEY") { ch, hello ->
        vaultOnly(hello)
        val st = ch.ask(AppChannel.C_SHOW, e.id ?: throw KeyFailure("This entry has no id: the KEY needs newer firmware."))
        if (st != 0x00) throw KeyFailure(AppChannel.pwStatusText(st))
        notice = "Look at your KEY: it is showing this login."
    }

    fun copyCode(e: AppChannel.ListEntry) = run("Asking the KEY for the code") { ch, hello ->
        vaultOnly(hello)
        copy(ch.otp(e.site))
        notice = "Code copied. It is cleared from the clipboard in 2 minutes."
    }

    /** SIGN IN ON THE SITE: ready the login on the KEY's screen, then open the
     *  site in an in-app browser tab so the owner signs in with the KEY in hand
     *  (the login is never sent to the phone). Mirrors the iPhone app. */
    fun signIn(e: AppChannel.ListEntry) = run("Asking the KEY") { ch, hello ->
        vaultOnly(hello)
        val why = ch.show(e.id)
        if (why != null) throw KeyFailure(why)
        notice = "On the KEY's screen. Opening ${e.site}."
        openSite(e.site)
    }

    /// The privacy policy, in the in-app browser. Needs no KEY (firmware issue #157).
    fun openPrivacy() = openSite(PRIVACY_URL)

    /** OPEN on the Change password page (firmware issue #167): the site's own change-password address where it
     *  serves one, else the site itself. A site that answers "found" to a made-up path is not believed. Asked
     *  only on this tap, of the site about to be opened; no cookies, nothing kept, nothing logged. */
    fun openChangePage(host: String) {
        if (opening) return
        opening = true
        scope.launch {
            val http = okhttp3.OkHttpClient.Builder().callTimeout(4, java.util.concurrent.TimeUnit.SECONDS).build()
            suspend fun status(url: String): Int? = kotlinx.coroutines.withContext(Dispatchers.IO) {
                try { http.newCall(okhttp3.Request.Builder().url(url).build()).execute().use { it.code } } catch (e: Exception) { null }
            }
            val real = async { status(io.favillakey.protocol.KeyMenu.ChangeLink.wellKnown(host)) }
            val fake = async { status(io.favillakey.protocol.KeyMenu.ChangeLink.madeUp(host)) }
            val served = io.favillakey.protocol.KeyMenu.ChangeLink.served(real.await(), fake.await())
            opening = false
            openSite(if (served) io.favillakey.protocol.KeyMenu.ChangeLink.wellKnown(host) else io.favillakey.protocol.KeyMenu.ChangeLink.site(host))
        }
    }

    private fun openSite(site: String) {
        val url = if (site.startsWith("http")) site else "https://$site"
        val uri = try { android.net.Uri.parse(url) } catch (e: Exception) { return }
        val night = (ctx.resources.configuration.uiMode and
            android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES
        val pal = if (night) DarkPalette else LightPalette
        val colors = androidx.browser.customtabs.CustomTabColorSchemeParams.Builder()
            .setToolbarColor(pal.bg.toArgb())
            .build()
        val tab = androidx.browser.customtabs.CustomTabsIntent.Builder()
            .setDefaultColorSchemeParams(colors)
            .setShowTitle(true)
            .build()
        tab.intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            tab.launchUrl(ctx, uri)
        } catch (e: Exception) {
            try {
                ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, uri)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (e2: Exception) {
                error = "No browser on the phone could open ${site}."
            }
        }
    }

    /** Voice sign-in (TYPE_LOGIN): recognise the spoken site name on the device,
     *  then have the KEY find the login and type it on the computer. Mirrors the
     *  iPhone app; the voice never leaves the phone. */
    /** False on a phone with no on-device speech service: the search bar has no mic there. Sample runs show it. */
    val voiceOffered: Boolean by lazy {
        if (demo != null) true
        else if (VoiceSignIn.way(ctx) !is VoiceSignIn.Way.None) true
        else { for (l in VoiceSignIn.report(ctx)) KeyClient.log(l); KeyClient.log("voice: no speech service without INTERNET: the mic is not shown"); false }
    }
    /** The mic is open: the search bar says so. */
    var listening by mutableStateOf(false)
    /** Under the search bar: what the mic needs (a voice model to fetch), or how fetching it is going. */
    var voiceNote by mutableStateOf<String?>(null)
    /** The language whose on-device voice model can be fetched, when the phone has none that fits. */
    var voiceModel by mutableStateOf<String?>(null)
    var voiceFetching by mutableStateOf(false)

    fun voiceSignIn() {
        if (demo != null) { notice = "Sample data: no KEY is asked."; return }
        if (job?.isActive == true || listening) return
        withMic {
            scope.launch {
                listening = true; error = null; notice = null; voiceNote = null; voiceModel = null
                val name: String? = try {
                    AppChannel.spokenName(VoiceSignIn.listen(ctx) { KeyClient.log(it) })
                } catch (e: VoiceSignIn.NeedsModel) { listening = false; voiceNote = e.text; voiceModel = e.tag; return@launch
                } catch (e: VoiceSignIn.VoiceFailure) { listening = false; error = e.text; return@launch
                } catch (e: Exception) { listening = false; error = "Voice sign-in couldn't start."; return@launch }
                listening = false
                if (name == null) { error = "Didn't catch a site name. Try: sign in to Forge PC."; return@launch }
                typeLoginRun(name)
            }
        }
    }

    /** The owner's tap: the phone fetches its own on-device voice model. Favilla sends nothing. */
    fun fetchVoiceModel() {
        val tag = voiceModel ?: return
        if (voiceFetching) return
        voiceFetching = true; voiceNote = "Asking the phone to fetch the voice model for ${VoiceSignIn.name(tag)}"
        scope.launch {
            val got = VoiceSignIn.fetchModel(ctx, tag) { voiceNote = it }
            voiceFetching = false
            if (got) voiceModel = null
        }
    }

    private fun typeLoginRun(name: String) = run("Asking the KEY to type $name") { ch, hello ->
        vaultOnly(hello)
        val (_, msg) = ch.typeLogin(name)
        notice = msg
    }

    /** Build a plan from a CSV export's text, using what's on the KEY now. */
    fun loadImportCsv(text: String, file: android.net.Uri? = null) {
        val parsed = io.favillakey.protocol.VaultImport.rows(text)
        if (parsed == null) { importNote = "That file doesn't look like a password export: no password column was found."; return }
        val (source, rows) = parsed
        val plan = io.favillakey.protocol.VaultImport.plan(rows, source, io.favillakey.protocol.VaultImport.OnKey(entries))
        if (plan.items.isEmpty()) { importNote = "Nothing to bring from that file: ${plan.skipped.size} entr${if (plan.skipped.size == 1) "y was" else "ies were"} skipped."; return }
        importPhase = null; importStop = null; importFile = file; importFileGone = null; importOther = 0; importStart = false; importPlan = plan
    }

    /** Build a plan from another app's direct hand-over (FIDO CXF 1.0). The text is not kept. */
    fun loadImportCxf(json: String) {
        val got = io.favillakey.protocol.VaultImport.readCxf(json)
        if (got == null) { importNote = "The other app's hand-over couldn't be read. Use a file instead."; return }
        val plan = io.favillakey.protocol.VaultImport.plan(got.rows, got.exporter.ifEmpty { "another app" }, io.favillakey.protocol.VaultImport.OnKey(entries))
        if (plan.items.isEmpty()) {
            importNote = if (plan.skipped.isEmpty()) "The other app handed over no logins." else "Nothing new to bring: ${plan.skipped.size} entr${if (plan.skipped.size == 1) "y was" else "ies were"} skipped."
            return
        }
        importPhase = null; importStop = null; importFile = null; importFileGone = null; importOther = got.other + got.noPassword; importStart = false; importPlan = plan
    }

    /** Delete the export file, if Android lets this app. */
    fun deleteImportFile() {
        val uri = importFile ?: return
        importFileGone = try { android.provider.DocumentsContract.deleteDocument(ctx.contentResolver, uri) } catch (e: Exception) { false }
        if (importFileGone == true) importFile = null
    }

    fun cancelImport() { importStop = "the import was closed"; importPlan = null; importPhase = null; importFile = null; importFileGone = null }
    fun stopImport(why: String) { if (importPhase is ImportPhase.Pin || importPhase is ImportPhase.Sending) importStop = why }

    /** Run the import window for the current plan. */
    fun runImport() {
        val plan = importPlan ?: return
        importStop = null
        run("Importing") { ch, hello ->
            vaultOnly(hello)
            val result = ImportRun.run(ch, plan.items, { importStop }) { importPhase = it }
            importPhase = result
            readList(ch)
        }
    }

    // ---- sealed folder

    fun openFolder() { folderShown = true; folder.lockIfIdle() }
    fun closeFolder() { folderShown = false; folder.lock(); folder.cleanExports() }

    /** Ask the KEY (VAULT PIN in, ENTER pressed) and open or make the folder. */
    fun folderUnlock() {
        val p = folder.begin()
        run("Asking the KEY") { ch, hello ->
            try {
                vaultOnly(hello)
                val answers = ch.folderOpen(p.challenges) { asking = "Press ENTER on the KEY to open the sealed folder" }
                if (folder.finish(p, answers)) sealPending()
            } catch (e: KeyFailure) { folder.failed(e.text) }
        }
    }

    /** Files from Favilla's own picker. The folder may have locked meanwhile: they are sealed all the same, or kept. */
    fun sealFolderFiles(uris: List<android.net.Uri>) {
        if (uris.isEmpty()) return
        scope.launch { keep(folder.add(uris)) }
    }

    /** Files shared into Favilla, one or several: sealed at once, open or locked. */
    fun onShared(uris: List<android.net.Uri>) {
        if (uris.isEmpty()) return
        screen = Screen.Vault
        folderShown = true
        scope.launch { keep(folder.add(uris)) }
    }
    private fun keep(left: List<android.net.Uri>) { if (left.isNotEmpty()) pendingShares = pendingShares + left }
    private fun sealPending() {
        val all = pendingShares
        if (all.isEmpty()) return
        pendingShares = emptyList()
        scope.launch { keep(folder.add(all)) }
    }

    fun shareExport(item: FolderStore.Item) {
        scope.launch { folder.export(item)?.let { onShareFiles(listOf(it)) } }
    }

    fun delete(e: AppChannel.ListEntry) = run("Asking the KEY") { ch, hello ->
        vaultOnly(hello)
        val body = AppChannel.pwDeleteBody(listOf(e.id ?: throw KeyFailure("This entry has no id."))) ?: throw KeyFailure("This entry can't be deleted from here.")
        onKey(ch, "Hold ENTER on the KEY to delete ${e.site}", AppChannel.C_PW_DELETE, body, AppChannel::pwStatusText)
        open = null; loginSub = null
        notice = "Deleted from your KEY."
        readList(ch)
    }

    fun makePassword() = run("The KEY is making a password") { ch, hello ->
        vaultOnly(hello)
        made = ch.genPw()
    }

    /** `pasted`: the password came in by the PASTE button, so the clipboard is cleared once the KEY has it. */
    fun save(site: String, user: String, pass: String, pasted: Boolean = false) {
        val body = try { AppChannel.pwSaveBody(null, site.trim(), user.trim(), pass) } catch (e: AppChannel.PwFieldProblem) { error = e.text; return }
        run("Asking the KEY") { ch, hello ->
            vaultOnly(hello)
            onKey(ch, "Hold ENTER on the KEY to save ${site.trim()}", AppChannel.C_PW_SAVE, body, AppChannel::pwStatusText)
            adding = false; made = ""
            notice = "Saved on your KEY." + (if (pasted && clearClipboardIf(pass)) " The pasted password has been cleared from this phone's clipboard." else "")
            readList(ch)
        }
    }

    // ---- a password the owner brings (firmware issue #133, 21 Dec 2026)

    /** The text on the clipboard, for the PASTE button (the phone may say that Favilla pasted). */
    fun clipboardText(): String? = try {
        ctx.getSystemService(ClipboardManager::class.java)?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString()?.trim('\n', '\r')?.takeIf { it.isNotEmpty() }
    } catch (e: Exception) { null }

    /** After a save: clear the clipboard if it still holds the pasted text. true if cleared. */
    private fun clearClipboardIf(text: String): Boolean {
        if (clipboardText() != text) return false
        return try { ctx.getSystemService(ClipboardManager::class.java)?.clearPrimaryClip(); true } catch (e: Exception) { false }
    }

    /** Change a login's password to one typed, pasted or made (PW_SAVE carrying the id). With `keepOld` the KEY
     *  keeps the old password as an "(old)" copy (flag 0x01) until the owner says the new one works. */
    fun changePassword(e: AppChannel.ListEntry, pass: String, keepOld: Boolean, pasted: Boolean) {
        val id = e.id ?: run { error = "This entry has no id: the KEY needs newer firmware."; return }
        fun body(flags: Int?) = AppChannel.pwSaveBody(id, e.site, e.user, pass, "", flags)
        try { body(null) } catch (ex: AppChannel.PwFieldProblem) { error = ex.text; return }
        if (pass.isEmpty()) { error = "Type or paste the new password first."; return }
        run("Asking the KEY") { ch, hello ->
            vaultOnly(hello)
            var second = false
            try {
                onKey(ch, "The KEY shows CHANGE ENTRY for ${e.site}. Hold ENTER there to save the new password.", AppChannel.C_PW_SAVE, body(if (keepOld) 0x01 else null), AppChannel::pwStatusText)
            } catch (x: PwFailed) {
                // 0x17: the KEY already holds an old copy for this login (an earlier change not yet confirmed).
                if (!keepOld || x.reason != 0x17) throw x
                second = true
                onKey(ch, "The KEY is already keeping an old copy for this login. Hold ENTER again to save this one without a second copy.", AppChannel.C_PW_SAVE, body(null), AppChannel::pwStatusText)
            }
            // A password the KEY made has to reach the site: copied for 2 minutes, to paste there.
            val wasMade = made.isNotEmpty() && made == pass
            changing = false; made = ""; loginSub = null
            var n = "The KEY has the new password for ${e.site}."
            if (wasMade) { copy(pass); n += " It is copied for 2 minutes: paste it into the site's new password box." }
            if (keepOld) n += if (second) " The old copy it was already keeping is still there until you tap NEW ONE WORKS." else " It is keeping the old one until you tap NEW ONE WORKS on this page."
            if (pasted && clearClipboardIf(pass)) n += " The pasted password has been cleared from this phone's clipboard."
            notice = n
            readList(ch)
        }
    }

    /** The old copy the KEY kept for this login on a change ("<site> (old)", same username), if any. */
    fun oldCopy(e: AppChannel.ListEntry): AppChannel.ListEntry? =
        entries.firstOrNull { Accounts.isOld(it) && it.site.removeSuffix(Accounts.OLD_SUFFIX) == e.site && it.user == e.user && it.id != null }

    /** The site took the new password: the old copy goes (PW_DELETE, a held ENTER). */
    fun newOneWorks(old: AppChannel.ListEntry) = run("Asking the KEY") { ch, hello ->
        vaultOnly(hello)
        val body = AppChannel.pwDeleteBody(listOf(old.id ?: throw KeyFailure("This entry has no id."))) ?: throw KeyFailure("This entry can't be deleted from here.")
        onKey(ch, KeyMenu.OldCopy.worksOnKey(old.site), AppChannel.C_PW_DELETE, body, AppChannel::pwStatusText)
        notice = KeyMenu.OldCopy.WORKS_DONE
        readList(ch)
    }

    /** The logins whose new password is waiting for an answer, each with the old copy the KEY kept. */
    val waitingChanges: List<Pair<AppChannel.ListEntry, AppChannel.ListEntry>> get() = Accounts.waiting(entries)

    /** "No": the site refused the new password, so the old one goes back into the login and the new one is
     *  removed (PW_PUT_BACK 0x60, KEY 11jk, firmware issue #184; a held ENTER). The KEY has the old
     *  password; the app never sees it. A KEY before 11jk answers 0x07 and the page says how to do it there. */
    fun putBack(old: AppChannel.ListEntry) = run("Asking the KEY") { ch, hello ->
        vaultOnly(hello)
        val body = old.id?.let { AppChannel.pwPutBackBody(it) } ?: throw KeyFailure("This entry has no id.")
        onKey(ch, KeyMenu.OldCopy.backOnKey(KeyMenu.OldCopy.siteOf(old.site)), AppChannel.C_PW_PUT_BACK, body, AppChannel::pwPutBackAck)
        notice = KeyMenu.OldCopy.BACK_DONE
        readList(ch)
    }

    /** PUT IT BACK on an old copy whose login is gone: it becomes the login again. PW_PUT_BACK where the
     *  KEY has it; a KEY before 11jk answers 0x07, and there an ordinary edit does it (PW_SAVE on the copy's
     *  id: the site less " (old)", the same username, no password so the KEY keeps it, an empty note). */
    fun putBackOnly(old: AppChannel.ListEntry) = run("Asking the KEY") { ch, hello ->
        vaultOnly(hello)
        val id = old.id ?: throw KeyFailure("This entry has no id.")
        val site = KeyMenu.OldCopy.siteOf(old.site)
        try {
            onKey(ch, KeyMenu.OldCopy.backOnKey(site), AppChannel.C_PW_PUT_BACK, AppChannel.pwPutBackBody(id) ?: throw KeyFailure("This entry has no id."), AppChannel::pwPutBackAck)
        } catch (e: KeyFailure) {
            if (e.text != KeyMenu.OldCopy.NEEDS_UPDATE) throw e
            onKey(ch, "Hold ENTER on the KEY to save the change to $site", AppChannel.C_PW_SAVE, AppChannel.pwSaveBody(id, site, old.user, "", ""), AppChannel::pwStatusText)
        }
        open = null; loginSub = null
        notice = KeyMenu.OldCopy.PUT_BACK_DONE
        readList(ch)
    }

    /** Edit an existing login's site, username or note (PW_SAVE carrying the id). Never its password
     *  (firmware issue #133): Change password does that, keeping the old one. */
    fun editLogin(e: AppChannel.ListEntry, site: String, user: String, note: String) {
        val id = e.id ?: run { error = "This entry has no id: the KEY needs newer firmware."; return }
        val body = try { AppChannel.pwSaveBody(id, site.trim(), user.trim(), "", note) } catch (ex: AppChannel.PwFieldProblem) { error = ex.text; return }
        run("Asking the KEY") { ch, hello ->
            vaultOnly(hello)
            onKey(ch, "Hold ENTER on the KEY to save the change to ${site.trim()}", AppChannel.C_PW_SAVE, body, AppChannel::pwStatusText)
            open = null; loginSub = null; made = ""
            notice = "Change saved on your KEY."
            readList(ch)
        }
    }

    /** Add or remove one of a login's other websites (PW_ALSO, issue #109). */
    fun also(add: Boolean, e: AppChannel.ListEntry, website: String) = run("Asking the KEY") { ch, hello ->
        vaultOnly(hello)
        val id = e.id ?: throw KeyFailure(AppChannel.pwAlsoAck(0x07, add))
        val w = website.trim()
        if (w.isEmpty()) throw KeyFailure("Type a website address first.")
        if (add) {
            io.favillakey.protocol.Sites.covering(listOf(e.site) + (e.websites ?: emptyList()), w)?.let {
                throw KeyFailure(AppChannel.pwAlsoCovered(it, io.favillakey.protocol.Sites.family(w)))
            }
            if ((e.websites?.size ?: 0) >= 8) throw KeyFailure(AppChannel.pwAlsoAck(0x12, true))
        }
        val body = AppChannel.pwAlsoBody(add, id, w) ?: throw KeyFailure(AppChannel.pwAlsoAck(0x07, add))
        onKey(ch,
            if (add) "On the KEY it shows ADD WEBSITE with this login and the address. Hold ENTER there."
            else "On the KEY it shows REMOVE WEBSITE with this login and the address. Hold ENTER there.",
            AppChannel.C_PW_ALSO, body) { st -> AppChannel.pwAlsoAck(st, add) }
        notice = if (add) "Website added." else "Website removed."
        readList(ch)
    }

    /** Join two logins into one account (PW_MERGE, a 2 s hold on the KEY). */
    fun merge(keep: AppChannel.ListEntry, other: AppChannel.ListEntry) = run("Asking the KEY") { ch, hello ->
        vaultOnly(hello)
        val k = keep.id; val o = other.id
        val body = if (k != null && o != null) AppChannel.pwMergeBody(k, o) else null
        if (body == null) throw KeyFailure("The KEY can't join these two.")
        onKey(ch, "On the KEY it shows SAME ACCOUNT? with ${keep.site} and ${other.site}. Hold ENTER there for 2 seconds.",
            AppChannel.C_PW_MERGE, body, AppChannel::pwMergeAck)
        notice = "Joined as one account."
        readList(ch)
    }

    /** Check breaches: have the KEY score what it hasn't, then run HEALTH rounds
     *  (k-anonymity against Have I Been Pwned) until the KEY wants no more. The
     *  verdicts come back with the next list read. Mirrors the iPhone app. */
    fun checkBreaches() = run("Checking breaches") { ch, hello ->
        vaultOnly(hello)
        var opening = 0; var unseen = 0
        try {
            ch.assess(24)?.let { opening = it.opening; unseen = it.unseen }
        } catch (e: KeyFailure) { throw e }
        if (opening > 0) { loading = "Scoring $opening"; delay(opening * 300L) }
        loading = "Checking breaches"
        var buckets = 0; var rounds = 0; var lastPending = -1
        while (rounds < 40) {
            rounds++
            val page = ch.health()
            if (page.prefixes.isEmpty()) { lastPending = page.pending; break }
            if (page.pending == lastPending && page.prefixes.isEmpty()) break
            lastPending = page.pending
            // Issue #143: the next few lists are fetched while one is being
            // sent. A fetch that failed is met only at its own turn, so a list
            // in the middle of being sent is always finished first.
            supervisorScope {
                val fetches = HashMap<Int, Deferred<List<String>>>()
                fun ahead(i: Int) {
                    for (j in i until minOf(i + AppChannel.HEALTH_AHEAD, page.prefixes.size))
                        if (j !in fetches) { val p = page.prefixes[j]; fetches[j] = async { Hibp.range(p) } }
                }
                try {
                    for ((i, prefix) in page.prefixes.withIndex()) {
                        ahead(i)
                        val suffixes = fetches.remove(i)!!.await()
                        ahead(i + 1)
                        ch.healthBucket(prefix, suffixes)
                        buckets++
                        loading = "Checking breaches ($buckets ${if (buckets == 1) "bucket" else "buckets"})"
                    }
                } finally {
                    fetches.values.forEach { it.cancel() }
                }
            }
        }
        val b = "$buckets ${if (buckets == 1) "bucket" else "buckets"}"
        notice = if (lastPending <= 0) "Checked $b. Every password the KEY has seen this sitting is checked."
            else "Checked $b. $lastPending not scored yet" + (if (unseen > opening) ": the KEY scores 24 per unlock. Lock and unlock the KEY and check again." else ". Check again in a moment.")
        readList(ch)
    }

    // ---- the vault backup courier (firmware issue #131, 19 Dec 2026)
    //
    // Backup and restore are in VAULT mode only: the courier runs on a VAULT
    // session (HELLO life 2, the VAULT PIN in). It runs when the owner taps
    // BACK UP NOW or RESTORE, or when the KEY asks: an asked bit in VAULT_INFO
    // (sent once on every VAULT session this model opens with the PIN in) or a
    // 0xBB nudge with bit0 or bit1 heard on that session. Never because dirty
    // is 1: the KEY decides when a backup is due. The sign-in sheet has its
    // own sessions and never looks at those bits.

    private var courierRan = false

    /** One run on an open VAULT session. The phone only carries ciphertext. */
    private suspend fun courier(ch: KeyChannel, hello: AppChannel.Hello, backup: Boolean) {
        courierRan = true
        VaultCourier.gate(hello.life)?.let { throw KeyFailure(it) }
        loading = if (backup) "Backing up the vault" else "Restoring the vault"
        val r = if (backup) VaultRun.backup(ch, { KeyClient.log(it) }, { loading = it })
                else VaultRun.restoreOnly(ch, { KeyClient.log(it) }, { loading = it })
        when (r) {
            is VaultOutcome.BackedUp -> notice = "Backed up. The relay holds ${r.records} record" + (if (r.records == 1) "." else "s.")
            is VaultOutcome.Restored -> notice =
                if (r.result == 11) "The relay has no backup for this KEY yet."
                else if (r.result != 0) VaultCourier.words(r.result)
                else "Restored: ${r.added} added, ${r.removed} removed."
            is VaultOutcome.Failed -> throw KeyFailure(VaultCourier.said(r.why, hello.life))
        }
        readVaultInfo(ch)
    }

    private suspend fun readVaultInfo(ch: KeyChannel): AppChannel.VaultInfo? = try {
        val i = VaultRun.info(ch)
        if (i.status == 0) { vaultInfo = i; vaultNote = null } else vaultNote = VaultCourier.words(i.status)
        i
    } catch (e: KeyFailure) {
        vaultNote = VaultCourier.said(e.text, 2); null
    }

    /** After a job on a VAULT session with the PIN in: VAULT_INFO, and the
     *  KEY's asks (its asked bits, or a nudge heard on this session). The same
     *  ask within 2 minutes is one run: the KEY keeps an ask that long. */
    private suspend fun vaultAsks(ch: KeyChannel, hello: AppChannel.Hello) {
        if (hello.life != 2) return
        if (courierRan) { courierRan = false; ch.vaultAsk = 0; return }
        val i = readVaultInfo(ch)
        val bits = ((i?.asked ?: 0) or ch.vaultAsk) and 3
        ch.vaultAsk = 0
        if (bits == 0) return
        val now = System.currentTimeMillis()
        if (bits == lastAsk && now - lastAskAt < 120_000) return
        lastAsk = bits; lastAskAt = now
        KeyClient.log("vault: the KEY asks %02x".format(bits))
        try { courier(ch, hello, bits and 1 != 0) } catch (e: KeyFailure) { error = e.text } finally { courierRan = false }
    }

    fun vaultBackup() = run("Backing up the vault") { ch, hello -> courier(ch, hello, true) }

    /** Restore: the relay's copy is checked by the KEY and merged into it. */
    fun vaultRestore() = run("Restoring the vault") { ch, hello -> courier(ch, hello, false) }

    /** The Backup page's Refresh, and the quiet look when VAULT comes to the
     *  front: one session, HELLO, and the asks. A KEY that is off or out of
     *  reach is not an error here. */
    fun vaultCheck(quiet: Boolean = true) {
        if (demo != null || !paired || job?.isActive == true) return
        if (!quiet) { run("Asking the KEY about its backup") { _, hello -> VaultCourier.gate(hello.life)?.let { throw KeyFailure(it) } }; return }
        job = scope.launch {
            courierRan = false
            try {
                KeyClient.session(ctx) { ch, hello -> life = hello.life; vaultAsks(ch, hello) }
            } catch (e: Exception) {
                KeyClient.log("vault check: ${(e as? KeyFailure)?.text ?: e.javaClass.simpleName}")
            } finally {
                loading = null; asking = null
            }
        }
    }

    fun openBackup() { error = null; notice = null; screen = Screen.Vault; backupShown = true; vaultCheck() }

    fun tidy() = run("Asking the KEY") { ch, hello ->
        vaultOnly(hello)
        val r = onKey(ch, "Hold ENTER on the KEY to tidy the extra copies", AppChannel.C_DUP_TIDY, ByteArray(0), AppChannel::dupTidyAck)
        notice = if (r.deleted == 1) "1 extra copy removed." else "${r.deleted} extra copies removed."
        readList(ch)
    }

    /** A sign-in link for another Nostr app (firmware issue #189): copied for 2 minutes, never kept. */
    fun copyLink(url: String) = copy(url)

    /** A copy that never leaves this phone and is cleared after 2 minutes. */
    private fun copy(text: String) {
        val cm = ctx.getSystemService(ClipboardManager::class.java) ?: return
        val clip = ClipData.newPlainText("Favilla", text)
        clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
        cm.setPrimaryClip(clip)
        scope.launch { delay(120_000); try { cm.clearPrimaryClip() } catch (e: Exception) { } }
    }

    // ---- pairing

    fun openPairing() {
        screen = Screen.Pair
        pairStep = null; pairCode = null; pairError = null; pairDone = false
        if (demo != null) return
        withBluetooth { search() }
    }

    fun search() {
        if (demo != null) return
        stopSearch()
        found.clear(); pairError = null
        try {
            scan = BleLink.startScan(ctx, log = { KeyClient.log(it) }, onFailed = { scope.launch { pairError = it } }) { f ->
                scope.launch {
                    val i = found.indexOfFirst { it.address == f.device.address }
                    val k = FoundKey(f, f.name, f.rssi)
                    if (i < 0) found.add(k) else if (kotlin.math.abs(found[i].rssi - f.rssi) > 6) found[i] = k
                }
            }
        } catch (e: KeyFailure) {
            pairError = e.text
        }
    }

    fun stopSearch() { BleLink.stopScan(ctx, scan); scan = null }

    fun pairWith(k: FoundKey) {
        val device = k.found?.device ?: return
        stopSearch()
        pairError = null; pairCode = null; pairStep = "Connecting to your KEY"
        scope.launch {
            try {
                KeyClient.pair(ctx, device, onStep = { pairStep = it }, onCode = { pairCode = it })
                paired = true; life = Store.lastLife; pairDone = true; pairStep = null; pairCode = null
                // The last page of pairing: ask to turn AutoFill on, if any of it is off (firmware issue #176).
                AutoFillState.refresh(ctx)
                if (AutoFillState.toAsk) autofillAsk = true
                // A new pairing sets Bluetooth, whatever was there before (firmware issue #180).
                chooseRoute("bluetooth")
            } catch (e: KeyFailure) {
                pairError = e.text; pairStep = null; pairCode = null
            } catch (e: Exception) {
                pairError = "Pairing stopped (${e.javaClass.simpleName}). Try again."; pairStep = null; pairCode = null
                KeyClient.log("pairing failure: $e")
            }
        }
    }

    /** The owner's own tap: everything the app holds for the KEY goes. */
    fun forgetPairing() {
        Store.forgetPairing()
        paired = false; life = 0; entries = emptyList(); loaded = false; dup = null; error = null; needsPairing = false
        notice = "This phone's pairing is forgotten. The KEY still lists the phone until you use Forget phones on it."
    }

    fun go(s: Screen) {
        error = null; notice = null
        if (s != Screen.Settings) settingsSub = null
        if (s != Screen.Pair) stopSearch()
        switchTo = 0
        screen = s
        changing = false
        if (s != Screen.Vault) { backupShown = false; if (linkShown) closeLink(); browsersShown = false }
        if (s == Screen.Vault && !loaded && paired && demo == null) refresh()
        else if (s == Screen.Vault) vaultCheck()
    }

    // ---- the hand-over page (open a door the KEY isn't in yet)

    /** 0 = not switching, 2 = waiting for VAULT, 3 = waiting for NOSTR. */
    var switchTo by mutableStateOf(0)

    /** Open a mode's door. If the KEY is in another mode, show the hand-over
     *  page until the KEY is switched (NOSTR over Wi-Fi needs no switch). */
    fun openDoor(target: Int) {
        error = null; notice = null
        if (target == 2) {
            if (!paired) { openPairing(); return }
            if (demo != null || life == 1 || life == 2) { go(Screen.Vault); return }
            switchTo = 2; screen = Screen.Home; peekLife()
            return
        }
        // NOSTR: over Wi-Fi no KEY mode is needed; over Bluetooth the KEY must be in NOSTR.
        if (demo != null || Store.nostrRoute == "wifi" || !paired || life == 3) { go(Screen.Nostr); return }
        switchTo = 3; screen = Screen.Home; peekLife()
    }

    fun finishSwitch() {
        val t = switchTo
        switchTo = 0
        when (t) { 2 -> go(Screen.Vault); 3 -> go(Screen.Nostr); else -> {} }
    }

    /** The hand-over page, over Bluetooth, waiting for NOSTR (firmware issue #180): null nothing to say,
     *  true the KEY answered on Wi-Fi, false not found over Bluetooth for a while. */
    var wifiSeen by mutableStateOf<Boolean?>(null)
    /** One tap on that page: use Wi-Fi, and open the client. */
    fun useWifi() { wifiSeen = null; chooseRoute("wifi"); if (switchTo == 3) finishSwitch() else go(Screen.Nostr) }

    private var peeking = false
    /** A quiet read of the KEY's mode (HELLO), to move the hand-over page on. */
    fun peekLife() {
        if (demo != null || !paired || peeking) return
        peeking = true
        scope.launch {
            try { life = KeyClient.session(ctx) { _, h -> h.life } } catch (e: Exception) {}
            finally { peeking = false }
        }
    }
}
