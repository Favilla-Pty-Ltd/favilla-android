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
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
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
    enum class Phase { Scan, Ask, Working, Waiting, Done, Failed }
    /** Where a sign-in the KEY scanned has got to (ScannedByKey). */
    enum class Stage { Sending, Waiting, SignedIn, Silent, NotCollected, NotTaken }

    var shown by mutableStateOf(false)
    var phase by mutableStateOf(Phase.Scan)
    var request by mutableStateOf<SignIn.Request?>(null)
    var line by mutableStateOf("")
    var failure by mutableStateOf("")
    /** After a yes: what to do next when there is no callback, or it could not be opened. */
    var after by mutableStateOf("")
    /** A request arrived while one was with the KEY: that one is kept. */
    var kept by mutableStateOf(false)

    private val answers = SignIn.Kept(SignIn.Words.HOLDS_MS)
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
        clearRetry()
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
                // The bunker key is the answer's author.
                val bunkerKey = try { org.json.JSONArray(message).optJSONObject(1)?.optString("pubkey") } catch (e: Exception) { null } ?: ""
                // Listen first, then to every relay the request named. A relay that does not answer is
                // named on the page and tried again (send).
                val then: suspend () -> Unit = { afterTaken(app, r) }
                if (send(app, Pending(r.name, r.client, bunkerKey, r.relays, message, "sign in with Favilla", System.currentTimeMillis() + SignIn.Words.HOLDS_MS, then))) then()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                failure = (e as? KeyFailure)?.text ?: "The KEY couldn't be reached. Keep it nearby, in NOSTR over Bluetooth, and try again."
                phase = Phase.Failed
            }
        }
    }

    private suspend fun afterTaken(app: Context, r: SignIn.Request) {
        after = SignIn.Words.waiting(r.name)
        phase = Phase.Waiting
        r.callback?.let { cb ->
            // Only after a yes, only https or the app's own scheme (SignIn.callback), and nothing added to it.
            try { app.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(cb)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            catch (e: Exception) { KeyClient.log("sign in with Favilla: the app's callback could not be opened") }
        }
        // "Signed in" only once the app has asked the KEY something.
        val asked = BunkerService.firstAsk(SignIn.Words.PATIENCE_MS)
        KeyClient.log("sign in with Favilla: " + if (asked) "the app has asked its first question" else "the app has not asked anything in 25 s")
        at = System.currentTimeMillis()
        if (asked) { after = SignIn.Words.signedIn(r.name); phase = Phase.Done }
        else { silent = true; failure = SignIn.Words.silent(r.name, byKey = false); phase = Phase.Failed }
    }

    // ---- a relay that did not answer (firmware issue #183, the iPhone bench of 2 Jan 2027)

    /** An answer on its way: kept in memory for as long as the KEY holds it (5 minutes), so a relay that
     *  did not answer can be tried again without asking the KEY. Never logged, never stored. */
    class Pending(val name: String, val client: String, val bunkerKey: String, val relays: List<String>, val message: String,
                  val what: String, val until: Long, val then: suspend () -> Unit)
    private var pending: Pending? = null
    private var retryJob: Job? = null
    private var sendingNow = false
    /** The relays that did not take the answer, how often it was tried, and until when it goes again. */
    var faults by mutableStateOf<List<String>>(emptyList())
    var tries by mutableStateOf(0)
    var retryUntil by mutableStateOf(0L)
    val canRetry: Boolean get() = faults.isNotEmpty() && retryUntil > System.currentTimeMillis()
    /** The link is offered once a second try has failed, or the 5 minutes are up. */
    val offerLink: Boolean get() = faults.isNotEmpty() && (tries >= 2 || !canRetry)
    private fun clearRetry() { pending = null; retryJob?.cancel(); retryJob = null; faults = emptyList(); tries = 0; retryUntil = 0L }

    /** Listen for the app, then its answer to every relay it named. True when one took it; else the page
     *  names the relays and it goes again every 20 s, or at TRY AGAIN, and `then` runs when one takes it. */
    suspend fun send(app: Context, p: Pending): Boolean = kotlinx.coroutines.withContext(Dispatchers.Main) {
        clearRetry()
        pending = p
        attempt(app)
    }

    private suspend fun attempt(app: Context): Boolean {
        val p = pending ?: return false
        tries++
        BunkerService.hold(p.client, p.bunkerKey, p.relays)
        // From now the app's requests come by relay: the relay service (a foreground service, so it
        // carries on behind the other app) takes what the held sockets hear to the KEY.
        if (!Store.bunkerOn) BunkerService.start(app)
        val up = BunkerService.heldReady(p.relays)
        KeyClient.log("sign-in: listening for the new app on $up of its ${p.relays.size} relay(s) before the answer goes")
        val failed = BunkerService.deliver(p.message, p.relays, if (tries == 1) p.what else "${p.what}, try $tries")
        if (pending !== p) return false                                   // closed, or a newer sign-in, meanwhile
        if (failed.isEmpty()) { pending = null; faults = emptyList(); retryUntil = 0L; return true }
        val now = System.currentTimeMillis()
        faults = failed.map { it.first }
        failure = SignIn.Words.relaysFailed(p.name, faults)
        retryUntil = if (now + SignIn.Words.RETRY_MS < p.until) p.until else 0L
        at = now; phase = Phase.Failed; shown = true
        retryJob?.cancel()
        retryJob = if (retryUntil > 0) scope.launch { kotlinx.coroutines.delay(SignIn.Words.RETRY_MS); retryNow(app) } else null
        return false
    }

    private suspend fun retryNow(app: Context) {
        val p = pending ?: return
        if (sendingNow) return
        sendingNow = true
        try {
            line = "Sending the answer to the app"; phase = Phase.Working
            if (attempt(app)) p.then()
        } finally { sendingNow = false }
    }

    /** The owner's TRY AGAIN on a relay that did not answer: now, not at the next try. */
    fun tryAgain(ctx: Context) {
        if (!canRetry || sendingNow) return
        val app = ctx.applicationContext
        retryJob?.cancel()
        retryJob = scope.launch { retryNow(app) }
    }

    /** The KEY scanned an app's code itself and the phone finished it (ScannedByKey): say what happened. */
    var byKey by mutableStateOf("")
    /** The page follows a sign-in the KEY scanned, and whose. */
    var scanned by mutableStateOf(false)
    var scannedName by mutableStateOf("")
    /** The app took the answer and never asked anything: its page needs a new code. */
    var silent by mutableStateOf(false)
    /** When the page last reached a result. */
    private var at = 0L
    /** The newest scan replaces whatever the page showed, unless a request of the owner's is with the KEY. */
    fun scannedByKey(name: String, stage: Stage, turnedOn: Boolean) {
        if (busy && !scanned) return
        if (stage == Stage.Sending) clearRetry()                          // a new scan replaces the last
        request = null; kept = false; scanned = true; scannedName = name; silent = false; failure = ""
        byKey = if (turnedOn) SignIn.Words.turnedOn("phone") else ""
        at = System.currentTimeMillis()
        when (stage) {
            Stage.Sending -> { line = "Sending the answer to the app"; phase = Phase.Working }
            Stage.Waiting -> { after = SignIn.Words.waiting(name); phase = Phase.Waiting }
            Stage.SignedIn -> { after = SignIn.Words.signedIn(name); phase = Phase.Done }
            Stage.Silent -> { silent = true; failure = SignIn.Words.silent(name, byKey = true); phase = Phase.Failed }
            Stage.NotCollected -> { failure = SignIn.Words.notCollected(name); phase = Phase.Failed }
            Stage.NotTaken -> { failure = SignIn.Words.relaysFailed(name, faults); phase = Phase.Failed }
        }
        shown = true
    }

    /** Favilla came to the front: a finished result older than this is put away. */
    fun closeIfStale(ms: Long) {
        if (shown && !busy && (phase == Phase.Done || phase == Phase.Failed) && at > 0 && System.currentTimeMillis() - at > ms) close()
    }

    /** Sample runs (debug builds only, no KEY). */
    fun sample(name: String) {
        request = SignIn.parse("nostrconnect://" + "ab".repeat(32) + "?relay=wss%3A%2F%2Frelay.favillakey.io&secret=sample&name=Nostr%20Vault")
        shown = true
        when (name) {
            "signin-ask" -> phase = Phase.Ask
            "signin-key" -> { phase = Phase.Working; line = "Press ENTER on your KEY" }
            "signin-done" -> { phase = Phase.Done; after = "Go back to Nostr Vault. It is signed in." }
            "signin-scanned" -> { shown = false; scannedByKey("Coracle", Stage.SignedIn, turnedOn = true) }
            "signin-waiting" -> { shown = false; scannedByKey("Coracle", Stage.Waiting, turnedOn = false) }
            "signin-silent" -> { shown = false; scannedByKey("Coracle", Stage.Silent, turnedOn = false) }
            "signin-relay", "signin-relay-link", "signin-link-copied" -> {
                shown = false
                faults = listOf("wss://bucket.coracle.social/"); tries = if (name == "signin-relay") 1 else 3
                retryUntil = if (name == "signin-link-copied") 0L else System.currentTimeMillis() + 240_000
                scannedByKey("noStrudel", Stage.NotTaken, turnedOn = false)
                if (name == "signin-link-copied") LinkInstead.sample()
            }
            else -> { phase = Phase.Failed; failure = Signer.NOT_NOSTR }
        }
    }

    /** The page closes. A run that has sent its answer is left to finish: the app may still ask. */
    fun close() {
        if (phase != Phase.Waiting) { job?.cancel(); job = null }
        clearRetry(); LinkInstead.leave()
        shown = false; request = null; kept = false; failure = ""; after = ""; byKey = ""; scanned = false; scannedName = ""; silent = false; at = 0
    }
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
        val name = r?.name?.ifEmpty { null } ?: SignInRun.scannedName.ifEmpty { null }
        when (SignInRun.phase) {
            SignInRun.Phase.Ask, SignInRun.Phase.Scan -> {
                Text("Sign in with your KEY?", style = Simple.title, color = c.ink)
                Card {
                    SectionLabel("AN APP ASKS TO SIGN IN", color = c.grey)
                    Text(name ?: "An app that gave no name", style = Brand.font(24, FontWeight.Bold), color = c.ink, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
                    Text("This name is what the app calls itself. Favilla cannot check it.", style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 6.dp))
                }
                WarnCard("Only if you just asked for this", "Any web page or app can open this request. If you did not start a sign-in a moment ago, tap STOP.")
                Text("It will be able to ask your KEY to sign as you. It cannot read your messages unless you turn that on. Your KEY still decides each time by its own signing mode, and your Nostr key never leaves the KEY.", style = Brand.body, color = c.ink)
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
                    StepRow(if (SignInRun.scanned) "Allowed on your KEY" else if (asking) line else "Press ENTER on your KEY", if (sending) StepState.Done else if (asking) StepState.Doing else StepState.Waiting)
                    StepRow("The answer goes to the app", if (sending) StepState.Doing else StepState.Waiting)
                }
                if (!SignInRun.scanned) Text("Your KEY shows NEW APP and the app's name. ENTER allows it, BACK declines.", style = Brand.small, color = c.grey)
                if (SignInRun.kept) Text("Another request arrived. This one is finished first.", style = Brand.small, color = c.brass)
            }
            SignInRun.Phase.Waiting -> {
                Text(SignIn.Words.waitingTitle(name ?: ""), style = Simple.title, color = c.ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Column {
                    StepRow("Allowed on your KEY", StepState.Done)
                    StepRow("The answer went to the app", StepState.Done)
                    StepRow("The app asks your KEY its first question", StepState.Doing)
                }
                Text(SignInRun.after, style = Brand.body, color = c.ink)
                if (SignInRun.byKey.isNotEmpty()) WarnCard("Sign for other apps is now on", SignInRun.byKey)
                BrandButton("CLOSE", filled = false) { SignInRun.close() }
            }
            SignInRun.Phase.Done -> {
                Text("Signed in", style = Simple.title, color = c.ink)
                Column {
                    StepRow("Allowed on your KEY", StepState.Done)
                    StepRow("The answer went to the app", StepState.Done)
                    StepRow("The app has asked your KEY", StepState.Done)
                }
                Text(SignInRun.after, style = Brand.body, color = c.ink)
                if (SignInRun.byKey.isNotEmpty()) WarnCard("Sign for other apps is now on", SignInRun.byKey)
                Text("Keep your KEY in NOSTR over Bluetooth while you use the app: it asks your KEY each time it signs.", style = Brand.small, color = c.grey)
                BrandButton("DONE") { SignInRun.close() }
            }
            SignInRun.Phase.Failed -> {
                Text(if (SignInRun.silent) "No word from " + SignIn.Words.app(name ?: "") else if (SignInRun.faults.isNotEmpty()) "The relay did not answer" else if (r == null) "Not taken" else "Not signed in", style = Simple.title, color = c.ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(SignInRun.failure, style = Brand.body, color = c.danger)
                if (SignInRun.byKey.isNotEmpty()) Text(SignInRun.byKey, style = Brand.small, color = c.grey)
                if (SignInRun.faults.isNotEmpty()) {
                    if (SignInRun.canRetry) {
                        Text(SignIn.Words.KEEPS_TRYING, style = Brand.small, color = c.grey)
                        BrandButton(SignIn.Words.TRY_AGAIN) { SignInRun.tryAgain(ctx) }
                    }
                    if (SignInRun.offerLink) LinkInsteadCard(name ?: "")
                } else if (r != null && Store.isPaired && Signer.on) BrandButton("TRY AGAIN") { SignInRun.phase = SignInRun.Phase.Ask; SignInRun.failure = "" }
                BrandButton("CLOSE", filled = false) { SignInRun.close() }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

/** A sign-in link made here instead, when the app's relay will not answer (firmware issue #183): made
 *  with the KEY, listened for, then copied for 2 minutes, marked sensitive. Never logged, never stored. */
object LinkInstead {
    enum class Phase { Idle, Working, Copied, Failed }
    var phase by mutableStateOf(Phase.Idle)
    var line by mutableStateOf("")
    var failure by mutableStateOf("")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null

    fun sample() { phase = Phase.Copied }
    fun leave() { job?.cancel(); job = null; phase = Phase.Idle; failure = "" }

    fun start(ctx: Context, name: String) {
        if (job?.isActive == true) return
        val app = ctx.applicationContext
        failure = ""; phase = Phase.Working; line = io.favillakey.protocol.BunkerLink.Words.CONNECTING
        job = scope.launch {
            try {
                val made = BunkerLinkWork.make(app, name) { line = it }
                val cm = app.getSystemService(android.content.ClipboardManager::class.java)
                val clip = android.content.ClipData.newPlainText("Favilla", made.url)
                clip.description.extras = android.os.PersistableBundle().apply { putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true) }
                cm?.setPrimaryClip(clip)
                scope.launch { kotlinx.coroutines.delay(120_000); try { cm?.clearPrimaryClip() } catch (e: Exception) { } }
                phase = Phase.Copied
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                failure = (e as? KeyFailure)?.text ?: "The KEY couldn't be reached. Keep it nearby, in NOSTR over Bluetooth, and try again."
                phase = Phase.Failed
            }
        }
    }
}

@Composable
private fun LinkInsteadCard(name: String) {
    val c = Brand.c
    val ctx = LocalContext.current
    val words = io.favillakey.protocol.BunkerLink.Words
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.card).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        when (LinkInstead.phase) {
            LinkInstead.Phase.Idle, LinkInstead.Phase.Failed -> {
                Text(SignIn.Words.stillFailed(name), style = Brand.font(14), color = c.ink)
                if (LinkInstead.phase == LinkInstead.Phase.Failed) Text(LinkInstead.failure, style = Brand.small, color = c.danger)
                BrandButton(SignIn.Words.LINK_INSTEAD, filled = false) { LinkInstead.start(ctx, name) }
            }
            LinkInstead.Phase.Working -> {
                Text(LinkInstead.line, style = Brand.font(17, FontWeight.SemiBold), color = c.ink)
                Text("Your KEY shows NEW APP and the app's name. ENTER allows it, BACK declines.", style = Brand.small, color = c.grey)
            }
            LinkInstead.Phase.Copied -> {
                Text("Link copied", style = Brand.font(17, FontWeight.SemiBold), color = c.ink)
                Text(SignIn.Words.linkCopied(name), style = Brand.font(14), color = c.ink)
                Text(words.WHAT_IT_IS, style = Brand.small, color = c.grey)
            }
        }
    }
}
