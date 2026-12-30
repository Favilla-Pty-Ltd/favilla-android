// NostrSignActivity.kt - the sheet another Nostr app on this phone opens with
// "nostrsigner:" (NIP-55; firmware issues #181 and #182). Android only.
//
// get_public_key from a new app: the sheet names the app, shows its icon and
// what it says it will ask for, ALLOW or NOT NOW; then the KEY asks once
// (ENTER). sign_event from an allowed app: no question on the phone, the KEY
// signs by its own rules, and the sheet only says what is happening.
//
// Held here (issue #181): who asks is the package Android names and its
// certificate, never anything in the request; a request with no caller is
// refused; permissions are shown, never granted; what comes back is checked
// before it is handed over; nothing of a request is logged or kept.
// Not built yet: the content providers, encrypt and decrypt, the web callback.
//
// A TEST: disabled in the manifest until the owner turns it on, in a build
// that offers it. NOT RUN ON A PHONE YET (written 30 Dec 2026).
package io.favillakey.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import io.favillakey.protocol.KeyFailure
import io.favillakey.protocol.Nip55
import io.favillakey.protocol.SignerApp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class NostrSignActivity : ComponentActivity() {
    private enum class Phase { Starting, Ask, Working, Failed }

    private var phase by mutableStateOf(Phase.Starting)
    private var appName by mutableStateOf("")
    private var appPkg by mutableStateOf("")
    private var changedCert by mutableStateOf(false)
    private var wants by mutableStateOf(listOf<String>())
    private var headline by mutableStateOf("Connecting to your KEY")
    private var line by mutableStateOf("")
    private var onKey by mutableStateOf(false)          // the request is with the KEY: it may be asking on its screen
    private var failure by mutableStateOf("")
    private var pairing by mutableStateOf(false)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null
    private val queue = ArrayDeque<Nip55.Request>()
    private val answers = ArrayList<Nip55.Answer>()
    private var choice: CompletableDeferred<Boolean>? = null
    private var who: Nip55.Caller? = null
    private var done = false

    private val askBluetooth = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { got ->
        if (got.values.all { it }) run() else fail(BleLink.NOT_ALLOWED)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // No text box here: never take the keyboard from the app behind (see SheetActivity).
        window.addFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
        Store.init(this)
        setResult(Activity.RESULT_CANCELED)
        val demo = if (BuildConfig.DEBUG) intent.getStringExtra("demo") else null
        if (demo != null) sample(demo) else {
            who = Signer.caller(this)
            who?.let { appPkg = it.pkg; appName = Signer.nameOf(this, it.pkg) }
            val first = read(intent)
            // What is not built yet (encrypt, decrypt, zap events) is answered at once as refused, with no
            // sheet: an app asks for these many times over in the background, and a page for each would
            // bury it. The app is told "rejected", as NIP-55 writes a refusal; nothing is guessed at.
            if (first != null && first.type in Nip55.later) {
                KeyClient.log("signer: ${who?.pkg ?: "no caller"} ${first.type}: not built yet, refused")
                finishRejected(first)
                return
            }
            first?.let { queue.addLast(it) }
            if (queue.isEmpty()) fail("The app's request couldn't be read.")
            else if (!BleLink.allowed(this)) askBluetooth.launch(arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT))
            else run()
        }
        setContent { FavillaTheme { Sheet() } }
    }

    /** Another request from the same app while the sheet is up (it asked with SINGLE_TOP): it joins the queue. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (done) return
        val r = read(intent) ?: return
        if (r.type in Nip55.later) { KeyClient.log("signer: ${who?.pkg ?: "no caller"} ${r.type}: not built yet, left out"); return }
        queue.addLast(r)
        if (job?.isActive != true && phase != Phase.Failed) run()
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
    }

    /** One request out of an intent. The payload is what follows "nostrsigner:", as the app wrote it. */
    private fun read(i: Intent): Nip55.Request? {
        val data = i.dataString ?: return null
        if (!data.startsWith("nostrsigner:")) return null
        var payload = data.removePrefix("nostrsigner:")
        // An app may have percent-encoded an event; plain JSON starts with a brace.
        if (payload.startsWith("%7B", ignoreCase = true)) payload = try { java.net.URLDecoder.decode(payload.replace("+", "%2B"), "UTF-8") } catch (e: Exception) { payload }
        val type = i.getStringExtra("type") ?: return null
        return Nip55.Request(type, payload, i.getStringExtra("id"), i.getStringExtra("current_user"), i.getStringExtra("permissions"))
    }

    private fun fail(text: String) { failure = text; phase = Phase.Failed }

    private fun run() {
        job = scope.launch {
            try {
                while (queue.isNotEmpty()) {
                    val req = queue.first()
                    when (val v = Nip55.decide(req, who, Signer.apps(), Signer.on && Store.isPaired)) {
                        is Nip55.Verdict.Refuse -> { KeyClient.log("signer: ${who?.pkg ?: "no caller"} ${req.type} refused"); fail(if (!Store.isPaired) KeyClient.NEVER_PAIRED else v.why); return@launch }
                        is Nip55.Verdict.Known -> { queue.removeFirst(); answers.add(Nip55.Answer(packageName, req.id, v.app.owner, null)) }
                        is Nip55.Verdict.Pair -> {
                            changedCert = v.changedCertificate
                            wants = Nip55.permissionLines(req.permissions)
                            phase = Phase.Ask
                            val c = CompletableDeferred<Boolean>(); choice = c
                            if (!c.await()) { queue.removeFirst(); finishRejected(req); return@launch }
                            pairing = true; phase = Phase.Working; headline = "Adding ${appName.ifEmpty { "the app" }}"; line = "Connecting to your KEY"
                            val app = KeyClient.session(this@NostrSignActivity) { ch, hello ->
                                Signer.allow(ch, hello, this@NostrSignActivity, v.caller) { s -> scope.launch { line = s } }
                            }
                            pairing = false
                            queue.removeFirst(); answers.add(Nip55.Answer(packageName, req.id, app.owner, null))
                        }
                        is Nip55.Verdict.Sign -> {
                            phase = Phase.Working; onKey = false
                            // One session for every signature waiting, so a batch does not connect again for each.
                            KeyClient.session(this@NostrSignActivity) { ch, hello ->
                                var next: Nip55.Verdict = v
                                while (true) {
                                    val cur = next as? Nip55.Verdict.Sign ?: break
                                    val r = queue.first()
                                    scope.launch { headline = "Signing " + Nip55.kindName(cur.event.kind); line = "Sent to your KEY"; onKey = false }
                                    val ev = Signer.sign(ch, hello, cur.app, cur.event) { scope.launch { onKey = true } }
                                    queue.removeFirst(); answers.add(Nip55.Answer(packageName, r.id, ev.sig ?: "", ev.json))
                                    next = if (queue.isEmpty()) Nip55.Verdict.Refuse("") else Nip55.decide(queue.first(), who, Signer.apps(), Signer.on)
                                }
                            }
                        }
                    }
                }
                finishOk()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                pairing = false
                fail((e as? KeyFailure)?.text ?: "The KEY couldn't be reached. Keep it nearby, in NOSTR over Bluetooth, and try again.")
            }
        }
    }

    /** Hand the answers to the app: one as plain extras, several as the `results` array. */
    private fun finishOk() {
        if (done) return
        done = true
        val out = Intent()
        if (answers.size == 1) {
            val a = answers[0]
            out.putExtra("result", a.result).putExtra("signature", a.result).putExtra("package", a.pkg)
            a.id?.let { out.putExtra("id", it) }
            a.event?.let { out.putExtra("event", it) }
        } else out.putExtra("results", Nip55.resultsJson(answers))
        setResult(Activity.RESULT_OK, out)
        finish()
    }

    /** NOT NOW: the app is told the owner said no, as NIP-55 writes it. */
    private fun finishRejected(req: Nip55.Request) {
        if (done) return
        done = true
        val out = Intent().putExtra("rejected", true).putExtra("package", packageName)
        req.id?.let { out.putExtra("id", it) }
        setResult(Activity.RESULT_OK, out)
        finish()
    }

    /** Close: whatever was already signed is still handed over; otherwise the app is told nothing came. */
    private fun close() {
        if (done) { finish(); return }
        job?.cancel()
        if (answers.isNotEmpty()) finishOk() else { done = true; setResult(Activity.RESULT_CANCELED); finish() }
    }

    private fun sample(name: String) {
        appName = "Amethyst"; appPkg = "com.vitorpamplona.amethyst"
        when (name) {
            "x-signer-new" -> { phase = Phase.Ask; wants = Nip55.permissionLines("[{\"type\":\"sign_event\",\"kind\":22242},{\"type\":\"sign_event\"},{\"type\":\"nip44_decrypt\"},{\"type\":\"nip44_encrypt\"}]") }
            "x-signer-key" -> { phase = Phase.Working; pairing = true; headline = "Adding Amethyst"; line = "Press ENTER on your KEY to allow it" }
            "x-signer-sign" -> { phase = Phase.Working; headline = "Signing a note"; line = "Sent to your KEY"; onKey = true }
            else -> fail(Signer.NOT_NOSTR)
        }
    }

    // ---- the sheet

    @Composable
    private fun AppCard(label: String) {
        val c = Brand.c
        val icon = remember(appPkg) { try { Signer.iconOf(this, appPkg)?.toBitmap(96, 96)?.asImageBitmap() } catch (e: Exception) { null } }
        Card {
            SectionLabel(label, color = c.grey)
            Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                if (icon != null) Image(icon, contentDescription = null, modifier = Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)))
                else Box(Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)).background(c.line))
                Column {
                    Text(appName.ifEmpty { "An app on this phone" }, style = Brand.font(24, FontWeight.Bold), color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (appPkg.isNotEmpty()) Text(appPkg, style = Brand.small, color = c.grey, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }

    @Composable
    private fun Sheet() {
        val c = Brand.c
        Column(Modifier.fillMaxSize().background(c.bg).safeDrawingPadding().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            Row(Modifier.fillMaxWidth().padding(top = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { Lockup(22, 15) }
                Pill("TEST", Tone.Warn)
                Text("Close", style = Brand.font(16), color = c.grey, modifier = Modifier.clickable { close() }.padding(start = 12.dp).padding(8.dp))
            }
            when (phase) {
                Phase.Starting -> { Text("Connecting to your KEY", style = Brand.headline, color = c.ink); if (appPkg.isNotEmpty()) AppCard("ASKED BY") }
                Phase.Ask -> {
                    Text("Let this app sign as you?", style = Brand.headline, color = c.ink)
                    AppCard("WANTS TO SIGN IN WITH YOUR KEY")
                    if (changedCert) Text("An app with this name was allowed before, signed by a different maker's key. This may not be the same app. If you did not just update or reinstall it, choose NOT NOW.", style = Brand.body, color = c.danger)
                    Text("It will be able to ask your KEY to sign as you and to read your messages. Your KEY still decides each time by its own signing mode, and your Nostr key never leaves the KEY.", style = Brand.body, color = c.ink)
                    if (wants.isNotEmpty()) Card {
                        SectionLabel("IT SAYS IT WILL ASK TO", color = c.grey)
                        for (w in wants.take(8)) Text(w, style = Brand.body, color = c.ink, modifier = Modifier.padding(top = 6.dp))
                        if (wants.size > 8) Text("and ${wants.size - 8} more", style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 6.dp))
                        Text("Shown for you to read. Nothing here is granted in advance.", style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 10.dp))
                    }
                    Text("Next, your KEY asks too: press ENTER there once.", style = Brand.small, color = c.grey)
                    BrandButton("ALLOW") { choice?.complete(true) }
                    BrandButton("NOT NOW", filled = false) { choice?.complete(false) }
                }
                Phase.Working -> {
                    Text(headline, style = Brand.headline, color = c.ink)
                    AppCard(if (pairing) "NEW APP" else "ASKED BY")
                    Column {
                        if (pairing) {
                            val asking = line.startsWith("Press") || line.startsWith("Go back")
                            val after = line.startsWith("Allowed")
                            StepRow(if (line == "Connecting to your KEY") line else "Connected to your KEY", if (line == "Connecting to your KEY") StepState.Doing else StepState.Done)
                            StepRow(if (asking) line else "Press ENTER on your KEY to allow it", if (after) StepState.Done else if (asking) StepState.Doing else StepState.Waiting)
                            StepRow("The app is signed in", if (after) StepState.Doing else StepState.Waiting)
                        } else {
                            StepRow("Sent to your KEY", if (onKey) StepState.Done else StepState.Doing)
                            StepRow("Your KEY signs it", if (onKey) StepState.Doing else StepState.Waiting)
                        }
                    }
                    Text(
                        if (pairing) "Your KEY shows NEW APP and the app's name. ENTER allows it, BACK declines."
                        else "If your KEY asks, check it there and press ENTER. In Auto mode it signs by itself.",
                        style = Brand.small, color = c.grey,
                    )
                }
                Phase.Failed -> {
                    Text(if (answers.isEmpty()) "Not done" else "Stopped part way", style = Brand.headline, color = c.ink)
                    if (appPkg.isNotEmpty()) AppCard("ASKED BY")
                    Text(failure, style = Brand.body, color = c.danger)
                    if (answers.isNotEmpty()) Text("${answers.size} already signed will still be handed to the app.", style = Brand.small, color = c.grey)
                    BrandButton("CLOSE", filled = false) { close() }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}
