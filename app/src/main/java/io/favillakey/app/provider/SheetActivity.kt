// SheetActivity.kt - the sheet the phone opens when the owner picks Favilla for
// a sign-in: it connects to the KEY, says what to do on the KEY, and hands the
// answer to the phone. The KEY sends the login; the app hands it over and keeps
// nothing. The twin of the iPhone app's AutoFill sheets (Shared/SignInView.swift,
// Shared/SaveToKey.swift, AutoFill/CredentialProviderViewController.swift).
//
// Four jobs: a password (FILL), a passkey sign-in (CTAP2 getAssertion), a new
// passkey (CTAP2 makeCredential, handed over with a "none" attestation) and a
// password to save (FIND, then PW_SAVE and PW_RESULT).
//
// NOT RUN ON A PHONE YET (written 2 Dec 2026 before the test phone arrived).
package io.favillakey.app.provider

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.credentials.CreatePasswordRequest
import androidx.credentials.CreatePasswordResponse
import androidx.credentials.CreatePublicKeyCredentialRequest
import androidx.credentials.CreatePublicKeyCredentialResponse
import androidx.credentials.GetCredentialResponse
import androidx.credentials.GetPublicKeyCredentialOption
import androidx.credentials.PasswordCredential
import androidx.credentials.PublicKeyCredential
import androidx.credentials.exceptions.CreateCredentialCancellationException
import androidx.credentials.exceptions.CreateCredentialUnknownException
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialUnknownException
import androidx.credentials.provider.CallingAppInfo
import androidx.credentials.provider.PendingIntentHandler
import android.service.autofill.Dataset
import android.view.autofill.AutofillId
import android.view.autofill.AutofillManager
import android.view.autofill.AutofillValue
import io.favillakey.app.BleLink
import io.favillakey.app.Brand
import io.favillakey.app.BrandButton
import io.favillakey.app.BuildConfig
import io.favillakey.app.Card
import io.favillakey.app.FavillaTheme
import io.favillakey.app.KeyClient
import io.favillakey.app.Lockup
import io.favillakey.app.PwFailed
import io.favillakey.app.SectionLabel
import io.favillakey.app.StepRow
import io.favillakey.app.StepState
import io.favillakey.app.Store
import io.favillakey.protocol.AppChannel
import io.favillakey.protocol.Ctap
import io.favillakey.protocol.KeyChannel
import io.favillakey.protocol.KeyFailure
import io.favillakey.protocol.Sites
import io.favillakey.protocol.WebAuthn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

class SheetActivity : ComponentActivity() {
    enum class Purpose { Password, PasskeySignIn, PasskeyCreate, SavePassword, Code, BunkerLink }

    private var purpose by mutableStateOf(Purpose.Password)
    private var site by mutableStateOf("")
    private var caller by mutableStateOf("")
    private var phase by mutableStateOf(0)             // 0 connecting, 1 waiting on the KEY, 2 done
    private var failure by mutableStateOf<String?>(null)
    private var change by mutableStateOf(false)        // saving: a login already on the KEY is changed
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null
    private var creating = false
    private var answered = false
    /** Opened from a password box by Android Autofill (FavillaAutofillService): the login goes into the two boxes. */
    private val autofill: Boolean get() = intent.action == FavillaAutofillService.FILL || intent.action == FavillaAutofillService.CODE || intent.action == FavillaAutofillService.BUNKER
    /** A bunker link (firmware issue #189): the line under the steps, and the link held until the owner
     *  fills it when the phone could not confirm it is listening. Never logged, never stored. */
    private var linkLine by mutableStateOf(io.favillakey.protocol.BunkerLink.Words.PRESS)
    private var heldLink: Intent? = null
    private var openFirst by mutableStateOf(false)

    private val askBluetooth = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { got ->
        if (got.values.all { it }) start() else failure = BleLink.NOT_ALLOWED
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // The sheet has no text box, so it must never take the keyboard (IME) away from the app behind it. Without
        // this flag Android makes this focusable window the keyboard's target; when the sheet closes after an autofill
        // the keyboard's binding to Chrome is left broken until the phone is restarted (10 Dec 2026, the owner's Pixel).
        window.addFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
        Store.init(this)
        val demo = if (BuildConfig.DEBUG) intent.getStringExtra("demo") else null
        if (demo != null) sample(demo) else if (!BleLink.allowed(this)) {
            describe()
            askBluetooth.launch(arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT))
        } else {
            describe()
            start()
        }
        setContent { FavillaTheme { Sheet() } }
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
    }

    // ---- what was asked, and by whom

    private val allowlist: String? by lazy {
        try { assets.open("privileged-apps.json").bufferedReader().use { it.readText() } } catch (e: Exception) { null }
    }

    /** The web origin a browser is asking for, checked against the published list of
     *  browsers allowed to speak for a site. null: the caller is an ordinary app. */
    private fun webOrigin(info: CallingAppInfo): String? {
        if (!info.isOriginPopulated()) return null
        val list = allowlist ?: throw KeyFailure("This build has no list of trusted browsers, so it can't sign in to a site from a browser.")
        val origin = try { info.getOrigin(list) } catch (e: IllegalStateException) {
            throw KeyFailure("${info.packageName} isn't a browser Favilla knows, so it can't ask for a site's sign-in.")
        }
        return origin ?: throw KeyFailure("The browser didn't say which site this is.")
    }

    private fun appName(pkg: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (e: Exception) { pkg }

    /** The site to ask the KEY about for a password: the page's host in a browser, a best guess from the app's name otherwise. */
    private fun siteOf(info: CallingAppInfo): String {
        val origin = webOrigin(info)
        return if (origin != null) Sites.host(origin) else (Sites.fromPackage(info.packageName) ?: info.packageName)
    }

    /** Fill in the sheet's heading before anything is asked of the KEY. */
    private fun describe() {
        if (autofill) {
            purpose = when (intent.action) { FavillaAutofillService.CODE -> Purpose.Code; FavillaAutofillService.BUNKER -> Purpose.BunkerLink; else -> Purpose.Password }
            site = intent.getStringExtra(FavillaAutofillService.SITE).orEmpty()
            caller = intent.getStringExtra(FavillaAutofillService.CALLER).orEmpty()
            if (site.isEmpty()) failure = "The request from the phone couldn't be read."
            return
        }
        try {
            if (intent.action == FavillaCredentialService.CREATE) {
                val req = PendingIntentHandler.retrieveProviderCreateCredentialRequest(intent) ?: return
                caller = appName(req.callingAppInfo.packageName)
                val r = req.callingRequest
                if (r is CreatePublicKeyCredentialRequest) {
                    purpose = Purpose.PasskeyCreate
                    site = JSONObject(r.requestJson).optJSONObject("rp")?.optString("id").orEmpty()
                } else {
                    purpose = Purpose.SavePassword
                    site = siteOf(req.callingAppInfo)
                }
            } else {
                val req = PendingIntentHandler.retrieveProviderGetCredentialRequest(intent) ?: return
                caller = appName(req.callingAppInfo.packageName)
                val pk = req.credentialOptions.firstOrNull { it is GetPublicKeyCredentialOption } as? GetPublicKeyCredentialOption
                if (intent.action == FavillaCredentialService.GET_PASSKEY && pk != null) {
                    purpose = Purpose.PasskeySignIn
                    site = JSONObject(pk.requestJson).optString("rpId")
                } else {
                    purpose = Purpose.Password
                    site = siteOf(req.callingAppInfo)
                }
            }
        } catch (e: KeyFailure) {
            failure = e.text
        } catch (e: Exception) {
            failure = "The request from the phone couldn't be read."
        }
        creating = purpose == Purpose.PasskeyCreate || purpose == Purpose.SavePassword
    }

    // ---- the work

    private fun start() {
        if (failure != null || job != null) return
        job = scope.launch {
            try {
                val result = Intent()
                if (purpose == Purpose.BunkerLink) {
                    if (!bunkerLink(result)) return@launch          // the owner fills it from the page
                    phase = 2
                    answered = true
                    setResult(Activity.RESULT_OK, result)
                    delay(450)
                    finish()
                    return@launch
                }
                KeyClient.session(this@SheetActivity) { ch, hello ->
                    if (hello.life == 1) throw KeyFailure("Your KEY is locked. Enter the VAULT PIN on the KEY, then try again.")
                    if (!hello.isVault) throw KeyFailure("Your KEY is in ${AppChannel.lifeName(hello.life)}. Sign-ins need its VAULT side: restart the KEY and choose VAULT.")
                    when (purpose) {
                        Purpose.Password -> password(ch, result)
                        Purpose.PasskeySignIn -> passkeySignIn(ch, result)
                        Purpose.PasskeyCreate -> passkeyCreate(ch, result)
                        Purpose.SavePassword -> savePassword(ch, result)
                        Purpose.Code -> code(ch, result)
                        Purpose.BunkerLink -> {}
                    }
                }
                phase = 2
                answered = true
                setResult(Activity.RESULT_OK, result)
                delay(450)        // long enough to see the tick
                finish()
            } catch (e: KeyFailure) {
                failure = e.text
            } catch (e: Exception) {
                KeyClient.log("sheet failure: $e")
                failure = "Something went wrong (${e.javaClass.simpleName})."
            }
        }
    }

    /** A new bunker link from the KEY into the box Autofill named (firmware issue #189). The phone listens
     *  for the link's new bunker key before the text goes in: the other app can send its `connect` a second
     *  later. False: the phone could not confirm that, so the page says "Open Favilla, then press Continue"
     *  and the owner fills the link with a tap. The link holds the secret: never logged, never stored. */
    private suspend fun bunkerLink(result: Intent): Boolean {
        val words = io.favillakey.protocol.BunkerLink.Words
        if (!io.favillakey.app.Parked.SIGN_FOR_OTHER_APPS || !Store.bunkerOn) throw KeyFailure(words.TURN_ON)
        val box = intent.getParcelableExtra(FavillaAutofillService.BOX_ID, AutofillId::class.java) ?: throw KeyFailure("The request from the phone couldn't be read.")
        val name = io.favillakey.protocol.BunkerLink.label(site)
        // One connection from BUNKER_INFO to BUNKER_MINT_RESULT: a disconnect wipes the held link.
        val made = KeyClient.session(this) { ch, hello ->
            if (!hello.isNostr) throw KeyFailure(words.NOT_NOSTR)
            phase = 1
            io.favillakey.protocol.BunkerLink.mint({ cmd, body -> ch.request(cmd, body, timeoutMs = 6000) }, name) { shown ->
                linkLine = if (shown) words.PRESS else words.PRESS_MENU
            }
        }
        val url = io.favillakey.protocol.BunkerLink.url(made.bunkerKey, made.info.relays, made.secret) ?: throw KeyFailure("The KEY's link couldn't be put together. Try again.")
        KeyClient.log("sheet: a sign-in link was allowed on the KEY (${made.info.relays.size} relay(s) in it)")
        linkLine = words.LISTENING
        // Listen before the text goes in. The relay service is a foreground service, so it carries on behind the app.
        val info = if (made.bunkerKey in made.info.all) made.info else made.info.copy(keys = (made.info.keys ?: emptyList()) + made.bunkerKey)
        if (!io.favillakey.app.BunkerService.running) { io.favillakey.app.BunkerService.start(this); for (i in 0 until 20) { if (io.favillakey.app.BunkerService.running) break; delay(100) } }
        val heard = io.favillakey.app.BunkerService.listenFor(info)
        KeyClient.log("sheet: " + if (heard) "listening for the link's key before it is filled" else "could not confirm listening; asking the owner to open Favilla")
        @Suppress("DEPRECATION")
        val data = Dataset.Builder()
        @Suppress("DEPRECATION")
        run { data.setValue(box, AutofillValue.forText(url)) }
        result.putExtra(AutofillManager.EXTRA_AUTHENTICATION_RESULT, data.build())
        if (heard) return true
        heldLink = result
        openFirst = true
        return false
    }

    /** The owner read "Open Favilla, then press Continue" and fills the link. */
    private fun fillHeldLink() {
        val r = heldLink ?: return
        heldLink = null
        answered = true
        setResult(Activity.RESULT_OK, r)
        finish()
    }

    /** A one-time code from the KEY, straight into the box (or the row of single-digit boxes) Autofill named. */
    private suspend fun code(ch: KeyChannel, result: Intent) {
        phase = 1
        val digits = ch.otp(site)
        val ids = intent.getParcelableArrayListExtra(FavillaAutofillService.CODE_IDS, AutofillId::class.java).orEmpty()
        if (ids.isEmpty()) throw KeyFailure("The request from the phone couldn't be read.")
        @Suppress("DEPRECATION")
        val data = Dataset.Builder()
        @Suppress("DEPRECATION")
        run {
            if (ids.size > 1 && ids.size == digits.length) ids.forEachIndexed { i, id -> data.setValue(id, AutofillValue.forText(digits[i].toString())) }
            else data.setValue(ids[0], AutofillValue.forText(digits))
        }
        result.putExtra(AutofillManager.EXTRA_AUTHENTICATION_RESULT, data.build())
    }

    private suspend fun password(ch: KeyChannel, result: Intent) {
        val login = ch.fill(site) { phase = 1 }
        Store.noteFill(Sites.family(site))          // the site's family and the time, never the login
        if (autofill) {
            // Straight into the boxes Autofill named; the phone fills them when this sheet closes.
            val userId = intent.getParcelableExtra(FavillaAutofillService.USER_ID, AutofillId::class.java)
            val passId = intent.getParcelableExtra(FavillaAutofillService.PASS_ID, AutofillId::class.java)
            @Suppress("DEPRECATION")
            val data = Dataset.Builder()
            @Suppress("DEPRECATION")
            run {
                userId?.let { data.setValue(it, AutofillValue.forText(login.user)) }
                passId?.let { data.setValue(it, AutofillValue.forText(login.password)) }
            }
            result.putExtra(AutofillManager.EXTRA_AUTHENTICATION_RESULT, data.build())
            return
        }
        PendingIntentHandler.setGetCredentialResponse(result, GetCredentialResponse(PasswordCredential(login.user, login.password)))
    }

    /** What both passkey jobs need from the caller: the hash to sign over, and the clientDataJSON when this app wrote it. */
    private class ClientData(val hash: ByteArray, val json: ByteArray?)

    private fun clientData(info: CallingAppInfo, given: ByteArray?, type: String, challenge: String, rpId: String): ClientData {
        val origin = webOrigin(info)
        if (origin != null) {
            // A browser: it checked the page against the site, and gives the hash of its own clientDataJSON.
            val host = Sites.host(origin)
            if (host != rpId && !host.endsWith(".$rpId")) throw KeyFailure("The page ($host) asked for a passkey for another site ($rpId).")
            if (given == null) throw KeyFailure("The browser didn't give what the KEY has to sign.")
            return ClientData(given, null)
        }
        if (given != null) return ClientData(given, null)
        // An app: the site's server checks this origin, the app's signing certificate, against its own list.
        val cert = info.signingInfo.apkContentsSigners.firstOrNull()?.toByteArray() ?: throw KeyFailure("The app asking has no signature to name it by.")
        val json = WebAuthn.clientDataJson(type, challenge, WebAuthn.appOrigin(Ctap.sha256(cert)), info.packageName)
        return ClientData(Ctap.sha256(json), json)
    }

    private suspend fun passkeySignIn(ch: KeyChannel, result: Intent) {
        val req = PendingIntentHandler.retrieveProviderGetCredentialRequest(intent) ?: throw KeyFailure("The request from the phone couldn't be read.")
        val opt = req.credentialOptions.first { it is GetPublicKeyCredentialOption } as GetPublicKeyCredentialOption
        val j = JSONObject(opt.requestJson)
        val rpId = j.getString("rpId")
        val allow = ArrayList<ByteArray>()
        j.optJSONArray("allowCredentials")?.let { a -> for (i in 0 until a.length()) allow.add(WebAuthn.unb64url(a.getJSONObject(i).getString("id"))) }
        val uv = j.optString("userVerification", "preferred") != "discouraged"
        val cd = clientData(req.callingAppInfo, opt.clientDataHash, "webauthn.get", j.getString("challenge"), rpId)
        val reply = ch.ctap(Ctap.getAssertion(rpId, cd.hash, allow, uv)) { phase = 1 }
        val a = try { Ctap.parseAssertion(reply) } catch (e: Ctap.Status) { throw KeyFailure(Ctap.statusText(e.status, false)) } catch (e: Ctap.Malformed) {
            throw KeyFailure("The KEY's reply couldn't be read.")
        }
        val problems = Ctap.check(a.authenticatorData, rpId)?.problems(uvRequired = j.optString("userVerification") == "required", creating = false) ?: listOf("the KEY's reply is too short")
        if (problems.isNotEmpty()) throw KeyFailure("Not signed in: " + problems.joinToString("; ") + ".")
        PendingIntentHandler.setGetCredentialResponse(result, GetCredentialResponse(PublicKeyCredential(WebAuthn.assertionJson(a, a.userHandle, cd.json))))
    }

    private suspend fun passkeyCreate(ch: KeyChannel, result: Intent) {
        val req = PendingIntentHandler.retrieveProviderCreateCredentialRequest(intent) ?: throw KeyFailure("The request from the phone couldn't be read.")
        val r = req.callingRequest as CreatePublicKeyCredentialRequest
        val j = JSONObject(r.requestJson)
        val rpId = j.getJSONObject("rp").optString("id").ifEmpty { throw KeyFailure("The site didn't say its name.") }
        val user = j.getJSONObject("user")
        val algs = ArrayList<Int>()
        j.optJSONArray("pubKeyCredParams")?.let { a -> for (i in 0 until a.length()) algs.add(a.getJSONObject(i).getInt("alg")) }
        val cd = clientData(req.callingAppInfo, r.clientDataHash, "webauthn.create", j.getString("challenge"), rpId)
        val name = user.optString("name").ifEmpty { user.optString("displayName") }
        val reply = ch.ctap(Ctap.makeCredential(rpId, cd.hash, WebAuthn.unb64url(user.getString("id")), name, algs)) { phase = 1 }
        // The phone is handed "none" with an empty statement, as the iPhone app does.
        val reg = try { Ctap.parseRegistration(reply) } catch (e: Ctap.Status) { throw KeyFailure(Ctap.statusText(e.status, true)) } catch (e: Ctap.Malformed) {
            throw KeyFailure("The KEY's reply couldn't be read.")
        }
        val uvRequired = j.optJSONObject("authenticatorSelection")?.optString("userVerification") == "required"
        val problems = Ctap.check(reg.authenticatorData, rpId)?.problems(uvRequired, creating = true) ?: listOf("the KEY's reply is too short")
        if (problems.isNotEmpty()) throw KeyFailure("No passkey made: " + problems.joinToString("; ") + ".")
        PendingIntentHandler.setCreateCredentialResponse(result, CreatePublicKeyCredentialResponse(WebAuthn.registrationJson(reg, cd.json)))
    }

    /** One login is a site family and a username: a save for a login the KEY has changes it (the old password kept as an "(old)" copy); otherwise it is a new entry. */
    private suspend fun savePassword(ch: KeyChannel, result: Intent) {
        val req = PendingIntentHandler.retrieveProviderCreateCredentialRequest(intent) ?: throw KeyFailure("The request from the phone couldn't be read.")
        val r = req.callingRequest as CreatePasswordRequest
        val have = try {
            val f = ch.find(site)
            f.hits.firstOrNull { Sites.sameFamily(it.site, site) && it.user.equals(r.id, ignoreCase = true) }
        } catch (e: KeyFailure) { null }                 // a KEY before 11gm has no FIND: saved as new
        change = have != null
        fun body(flags: Int?) = try {
            AppChannel.pwSaveBody(have?.id, have?.site ?: Sites.family(site), r.id, r.password, "", flags)
        } catch (e: AppChannel.PwFieldProblem) { throw KeyFailure(e.text) }
        try {
            KeyClient.onKey(ch, AppChannel.C_PW_SAVE, body(if (have != null) 0x01 else null), AppChannel::pwStatusText) { phase = 1 }
        } catch (e: PwFailed) {
            // 0x17: the KEY already holds an older copy for this login, so there is nothing to keep again.
            if (have == null || e.reason != 0x17) throw e
            KeyClient.onKey(ch, AppChannel.C_PW_SAVE, body(null), AppChannel::pwStatusText) { phase = 1 }
        }
        PendingIntentHandler.setCreateCredentialResponse(result, CreatePasswordResponse())
    }

    /** Close: the phone is told the owner stopped, or what went wrong. Never a login. */
    private fun close() {
        if (!answered && autofill) { job?.cancel(); setResult(Activity.RESULT_CANCELED); finish(); return }
        if (!answered) {
            job?.cancel()
            val result = Intent()
            val why = failure
            try {
                if (creating) PendingIntentHandler.setCreateCredentialException(result, if (why != null) CreateCredentialUnknownException(why) else CreateCredentialCancellationException())
                else PendingIntentHandler.setGetCredentialException(result, if (why != null) GetCredentialUnknownException(why) else GetCredentialCancellationException())
            } catch (e: Exception) { }
            setResult(Activity.RESULT_OK, result)
        }
        finish()
    }

    // ---- sample runs, for the screenshots

    private fun sample(name: String) {
        site = "example.com"; caller = "Chrome"
        when {
            name.startsWith("x-passkey") -> { purpose = Purpose.PasskeySignIn; phase = 1 }
            name.startsWith("x-create") -> { purpose = Purpose.PasskeyCreate; phase = 1 }
            name.startsWith("x-save") -> { purpose = Purpose.SavePassword; phase = 1; change = name.endsWith("change") }
            name.startsWith("x-code") -> { purpose = Purpose.Code; phase = 1 }
            name.startsWith("x-bunker-open") -> { purpose = Purpose.BunkerLink; site = "coracle.social"; phase = 1; openFirst = true }
            name.startsWith("x-bunker-failed") -> { purpose = Purpose.BunkerLink; site = "coracle.social"; failure = io.favillakey.protocol.BunkerLink.Words.NOT_NOSTR }
            name.startsWith("x-bunker") -> { purpose = Purpose.BunkerLink; site = "coracle.social"; phase = 1 }
            name.startsWith("x-failed") -> { purpose = Purpose.Password; failure = AppChannel.fillStatusText(0x03) }
            name.startsWith("x-waiting") -> { purpose = Purpose.Password; phase = 1 }
            else -> { purpose = Purpose.Password; phase = 0 }
        }
        creating = purpose == Purpose.PasskeyCreate || purpose == Purpose.SavePassword
    }

    // ---- the sheet

    @androidx.compose.runtime.Composable
    private fun Sheet() {
        val c = Brand.c
        val failed = failure
        val headline = when {
            failed != null -> when (purpose) { Purpose.PasskeyCreate -> "No passkey made"; Purpose.SavePassword -> "Not saved"; Purpose.Code -> "No code filled"; Purpose.BunkerLink -> "No link made"; else -> "Not signed in" }
            phase == 2 -> when (purpose) { Purpose.PasskeyCreate -> "Passkey made"; Purpose.SavePassword -> "Saved on your KEY"; Purpose.Code -> "Code filled"; Purpose.BunkerLink -> "Link filled"; else -> "Signed in" }
            phase == 1 -> when (purpose) { Purpose.Password -> "Choose the login on your KEY"; Purpose.SavePassword -> "Hold ENTER on your KEY"; Purpose.Code -> "Choose the code on your KEY"; Purpose.BunkerLink -> if (openFirst) io.favillakey.protocol.BunkerLink.Words.OPEN_FIRST else io.favillakey.protocol.BunkerLink.Words.TITLE; else -> "Approve on your KEY" }
            else -> "Connecting to your KEY"
        }
        val label = when (purpose) { Purpose.PasskeyCreate -> "MAKING A PASSKEY FOR"; Purpose.SavePassword -> "SAVING A PASSWORD FOR"; Purpose.Code -> "ONE-TIME CODE FOR"; Purpose.BunkerLink -> "NEW APP"; else -> "SIGNING IN TO" }
        val second = when (purpose) {
            Purpose.Password -> "Pick the login on the KEY, press ENTER"
            Purpose.PasskeySignIn -> "Check the site on the KEY, press to sign in"
            Purpose.PasskeyCreate -> "Check the site on the KEY, press to make it"
            Purpose.SavePassword -> if (change) "CHANGE ENTRY on the KEY: hold ENTER" else "NEW ENTRY on the KEY: hold ENTER"
            Purpose.Code -> "Pick the code on the KEY, press ENTER"
            Purpose.BunkerLink -> if (linkLine == io.favillakey.protocol.BunkerLink.Words.LISTENING) "Allowed on your KEY" else linkLine
        }
        val who = caller.ifEmpty { "The app" }
        val third = when (purpose) {
            Purpose.PasskeyCreate -> "The site saves your passkey"
            Purpose.SavePassword -> if (change) "The old password is kept as an (old) copy" else "Favilla offers it at your next sign-in"
            Purpose.Code -> "The phone fills in the code"
            Purpose.BunkerLink -> "The link goes into the box"
            // A passkey sign-in can be for a browser on another device that handed it to
            // this phone, so the line names no app (firmware issue #135).
            Purpose.PasskeySignIn -> "The site signs you in"
            else -> "$who signs you in"
        }
        Column(Modifier.fillMaxSize().background(c.bg).safeDrawingPadding().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            Row(Modifier.fillMaxWidth().padding(top = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { Lockup(22, 15) }
                Text("Close", style = Brand.font(16), color = c.grey, modifier = Modifier.clickable { close() }.padding(8.dp))
            }
            Text(headline, style = Brand.headline, color = c.ink)
            Card {
                SectionLabel(label, color = c.grey)
                Text(if (purpose == Purpose.BunkerLink) io.favillakey.protocol.BunkerLink.label(site) else site.ifEmpty { "this app" }, style = Brand.font(30, FontWeight.Bold), color = c.ink, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
                if (caller.isNotEmpty()) Text("Asked by $caller", style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 2.dp))
            }
            if (failed != null) {
                Text(failed, style = Brand.body, color = c.danger)
                BrandButton("CLOSE", filled = false) { close() }
            } else if (purpose == Purpose.BunkerLink && openFirst) {
                Text(io.favillakey.protocol.BunkerLink.Words.openFirstWhy("phone"), style = Brand.body, color = c.grey)
                BrandButton(io.favillakey.protocol.BunkerLink.Words.FILL) { fillHeldLink() }
            } else {
                Column {
                    StepRow(if (phase >= 1) "Connected to your KEY" else "Connecting to your KEY", if (phase >= 1) StepState.Done else StepState.Doing)
                    val listening = purpose == Purpose.BunkerLink && linkLine == io.favillakey.protocol.BunkerLink.Words.LISTENING
                    StepRow(second, if (phase >= 2 || listening) StepState.Done else if (phase == 1) StepState.Doing else StepState.Waiting)
                    if (purpose == Purpose.BunkerLink) StepRow(io.favillakey.protocol.BunkerLink.Words.LISTENING, if (phase >= 2) StepState.Done else if (listening) StepState.Doing else StepState.Waiting)
                    StepRow(third, if (phase >= 2) StepState.Done else StepState.Waiting)
                }
                if (phase == 1) Text(
                    when (purpose) {
                        Purpose.Password -> "The KEY shows the login for this site. Press ENTER there."
                        Purpose.PasskeySignIn -> "The KEY shows the site. Press ENTER there to sign in."
                        Purpose.PasskeyCreate -> "The KEY shows the site. Press ENTER there to make the passkey."
                        Purpose.SavePassword -> "The KEY shows the entry. Hold ENTER there to save it."
                        Purpose.Code -> "The KEY shows the code for this site. Press ENTER there."
                        Purpose.BunkerLink -> io.favillakey.protocol.BunkerLink.Words.KEY_SHOWS + " " + io.favillakey.protocol.BunkerLink.Words.WHAT_IT_IS
                    },
                    style = Brand.small, color = c.grey,
                )
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}
