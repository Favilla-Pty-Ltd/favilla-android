// SignInWithFavilla.kt - "Sign in with Favilla" (firmware issue #183, KEY
// 11jh): another Nostr app's nostrconnect request, scanned in the app or
// opened as https://favillakey.io/connect/#... The page names the app, asks
// ALLOW or STOP, then the KEY asks once (ENTER). The KEY makes the answer; the
// phone carries it to the relays the request named, keeps it a minute for the
// same request opened again, and opens the app's callback.
// The bytes and rules are protocol/.../SignIn.kt (the iPhone app's
// Shared/SignIn.swift, the same vectors).
//
// Any web page can open the link: nothing is relaxed for it, and nothing is
// asked of the KEY before ALLOW. The request holds the secret: it is never
// logged and never stored (only its client key and relays are kept, to listen
// there while the app is paired).
//
// A TEST (Parked.SIGN_FOR_OTHER_APPS): afterwards the other app's requests
// reach the KEY through the relay service, which is a test here too.
// NOT RUN ON A PHONE YET (written 30 Dec 2026).
package io.favillakey.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.favillakey.protocol.KeyFailure
import io.favillakey.protocol.SignIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

object SignInRun {
    enum class Phase { Scan, Ask, Working, Done, Failed }

    var shown by mutableStateOf(false)
    var phase by mutableStateOf(Phase.Scan)
    var request by mutableStateOf<SignIn.Request?>(null)
    var line by mutableStateOf("")
    var failure by mutableStateOf("")
    /** After a yes: what to do next when there is no callback, or it could not be opened. */
    var after by mutableStateOf("")
    /** A request arrived while one was with the KEY: that one is kept. */
    var kept by mutableStateOf(false)

    private val answers = SignIn.Kept()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null
    val busy: Boolean get() = job?.isActive == true

    const val NOT_OFFERED = "This build of Favilla does not have Sign in with Favilla yet."
    const val OFF = "Sign for other apps is off. Turn it on in Favilla: Settings > Connection. Then open the request again."
    const val NOT_ONE = "That is not a sign-in request. Favilla takes a Nostr app's \"nostrconnect\" code."

    /** Settings > Connection > Scan another app's code. */
    fun openScan() { if (busy) return; request = null; failure = ""; kept = false; phase = Phase.Scan; shown = true }

    /** A scanned code, or a link opened from outside the app. Never logged: it holds the secret. */
    fun take(text: String?) {
        if (busy) { kept = true; shown = true; return }
        kept = false; failure = ""; after = ""; shown = true
        if (!Parked.SIGN_FOR_OTHER_APPS) { request = null; failure = NOT_OFFERED; phase = Phase.Failed; return }
        val r = text?.let { SignIn.parse(it) }
        KeyClient.log("sign in with Favilla: a request " + if (r != null) "read" else "refused as unreadable")
        if (r == null) { request = null; failure = NOT_ONE; phase = Phase.Failed; return }
        request = r
        if (!Store.isPaired) { failure = KeyClient.NEVER_PAIRED; phase = Phase.Failed; return }
        if (!Signer.on) { failure = OFF; phase = Phase.Failed; return }
        phase = Phase.Ask
    }

    fun allow(ctx: Context) {
        val r = request ?: return
        if (busy) return
        val app = ctx.applicationContext
        phase = Phase.Working; line = "Connecting to your KEY"
        job = scope.launch {
            try {
                var message = answers.get(r)
                if (message == null) {
                    val got = KeyClient.session(app) { ch, hello ->
                        if (!hello.isNostr) throw KeyFailure(Signer.NOT_NOSTR)
                        SignIn.accept({ cmd, body -> ch.request(cmd, body, timeoutMs = 8000) }, r,
                            onAsking = { shown -> scope.launch { line = if (shown) "Press ENTER on your KEY" else "Go back to the KEY's home page" } },
                            stray = { BunkerService.stray(it) })
                    }
                    message = got.second
                    answers.put(r, message)
                    // Listen for this app on its own relays too, for as long as it is paired.
                    Store.signInRelays = SignIn.withRelays(Store.signInRelays, r)
                    KeyClient.log("sign in with Favilla: allowed on the KEY")
                } else KeyClient.log("sign in with Favilla: the same request again within a minute, the same answer")
                line = "Sending the answer to the app"
                val taken = BunkerService.publishTo(listOf(message), r.relays)
                if (taken == 0) throw KeyFailure("Your KEY said yes, but none of the app's relays took the answer. Check this phone's internet, then open the same request again within a minute: the KEY will not ask twice.")
                // From now the app's requests come by relay: the relay service carries them to the KEY.
                if (!Store.bunkerOn) BunkerService.start(app) else BunkerService.refresh()
                after = "Go back to ${r.name.ifEmpty { "the app" }}. It is signed in."
                phase = Phase.Done
                r.callback?.let { cb ->
                    // Only after a yes, only https or the app's own scheme (SignIn.callback), and nothing added to it.
                    try { app.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(cb)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    catch (e: Exception) { KeyClient.log("sign in with Favilla: the app's callback could not be opened") }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                failure = (e as? KeyFailure)?.text ?: "The KEY couldn't be reached. Keep it nearby, in NOSTR over Bluetooth, and try again."
                phase = Phase.Failed
            }
        }
    }

    /** The KEY scanned an app's code itself and the phone finished it (ScannedByKey): say what happened. */
    var byKey by mutableStateOf("")
    fun scannedByKey(name: String, found: Boolean, published: Boolean, turnedOn: Boolean) {
        if (busy) return
        request = null; kept = false
        val app = name.ifEmpty { "The app" }
        byKey = if (turnedOn) "Sign for other apps was off. Favilla has turned it on, so this phone can carry the app's requests to your KEY." else ""
        if (found && published) { after = "$app is signed in. Your KEY scanned its code, and this phone has sent the KEY's answer to the app."; failure = ""; phase = Phase.Done }
        else {
            failure = if (!found) "Your KEY scanned $app's code, but its answer was not there to collect. On the KEY, scan the code again."
                else "Your KEY scanned $app's code and said yes, but none of the app's relays took the answer. Check this phone's internet, then scan the code again on the KEY."
            phase = Phase.Failed
        }
        shown = true
    }

    /** Sample runs (debug builds only, no KEY). */
    fun sample(name: String) {
        request = SignIn.parse("nostrconnect://" + "ab".repeat(32) + "?relay=wss%3A%2F%2Frelay.favillakey.io&secret=sample&name=Nostr%20Vault")
        shown = true
        when (name) {
            "signin-ask" -> phase = Phase.Ask
            "signin-key" -> { phase = Phase.Working; line = "Press ENTER on your KEY" }
            "signin-done" -> { phase = Phase.Done; after = "Go back to Nostr Vault. It is signed in." }
            "signin-scanned" -> { shown = false; scannedByKey("Coracle", found = true, published = true, turnedOn = true) }
            else -> { phase = Phase.Failed; failure = Signer.NOT_NOSTR }
        }
    }

    fun close() { job?.cancel(); job = null; shown = false; request = null; kept = false; failure = ""; after = ""; byKey = "" }
}

@Composable
fun SignInScreen() {
    val c = Brand.c
    val ctx = LocalContext.current
    val r = SignInRun.request
    if (SignInRun.phase == SignInRun.Phase.Scan) {
        BtcScanner(
            prompt = "Point this phone at the other app's sign-in code.", title = "Scan the app's code",
            onCancel = { SignInRun.close() },
            onResult = { s -> SignInRun.take((s as? Scanned.Text)?.text) },
        )
        return
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { BackRound("Close") { SignInRun.close() } }
            Pill("TEST", Tone.Warn)
        }
        val name = r?.name?.ifEmpty { null }
        when (SignInRun.phase) {
            SignInRun.Phase.Ask, SignInRun.Phase.Scan -> {
                Text("Sign in with your KEY?", style = Simple.title, color = c.ink)
                Card {
                    SectionLabel("AN APP ASKS TO SIGN IN", color = c.grey)
                    Text(name ?: "An app that gave no name", style = Brand.font(24, FontWeight.Bold), color = c.ink, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
                    Text("This name is what the app calls itself. Favilla cannot check it.", style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 6.dp))
                }
                WarnCard("Only if you just asked for this", "Any web page or app can open this request. If you did not start a sign-in a moment ago, tap STOP.")
                Text("It will be able to ask your KEY to sign as you and to read your messages. Your KEY still decides each time by its own signing mode, and your Nostr key never leaves the KEY.", style = Brand.body, color = c.ink)
                Text("Next, your KEY asks too: press ENTER there once.", style = Brand.small, color = c.grey)
                BrandButton("ALLOW") { SignInRun.allow(ctx) }
                BrandButton("STOP", filled = false) { SignInRun.close() }
            }
            SignInRun.Phase.Working -> {
                Text("Signing in" + (name?.let { " to $it" } ?: ""), style = Simple.title, color = c.ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val line = SignInRun.line
                val asking = line.startsWith("Press") || line.startsWith("Go back")
                val sending = line.startsWith("Sending")
                Column {
                    StepRow(if (line == "Connecting to your KEY") line else "Connected to your KEY", if (line == "Connecting to your KEY") StepState.Doing else StepState.Done)
                    StepRow(if (asking) line else "Press ENTER on your KEY", if (sending) StepState.Done else if (asking) StepState.Doing else StepState.Waiting)
                    StepRow("The answer goes to the app", if (sending) StepState.Doing else StepState.Waiting)
                }
                Text("Your KEY shows NEW APP and the app's name. ENTER allows it, BACK declines.", style = Brand.small, color = c.grey)
                if (SignInRun.kept) Text("Another request arrived. This one is finished first.", style = Brand.small, color = c.brass)
            }
            SignInRun.Phase.Done -> {
                Text("Signed in", style = Simple.title, color = c.ink)
                Column {
                    StepRow("Allowed on your KEY", StepState.Done)
                    StepRow("The answer went to the app", StepState.Done)
                }
                Text(SignInRun.after, style = Brand.body, color = c.ink)
                if (SignInRun.byKey.isNotEmpty()) WarnCard("Sign for other apps is now on", SignInRun.byKey)
                Text("Keep your KEY in NOSTR over Bluetooth while you use the app: it asks your KEY each time it signs.", style = Brand.small, color = c.grey)
                BrandButton("DONE") { SignInRun.close() }
            }
            SignInRun.Phase.Failed -> {
                Text(if (r == null) "Not taken" else "Not signed in", style = Simple.title, color = c.ink)
                Text(SignInRun.failure, style = Brand.body, color = c.danger)
                if (SignInRun.byKey.isNotEmpty()) Text(SignInRun.byKey, style = Brand.small, color = c.grey)
                if (r != null && Store.isPaired && Signer.on) BrandButton("TRY AGAIN") { SignInRun.phase = SignInRun.Phase.Ask; SignInRun.failure = "" }
                BrandButton("CLOSE", filled = false) { SignInRun.close() }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}
