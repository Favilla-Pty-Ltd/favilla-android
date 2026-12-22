// BrowserLinkViews.kt - the pages of the browser link (firmware issue #136, 21
// Dec 2026): the scanner, the pairing page and its warning, the run with its
// waiting states, and the list of paired browsers. Twin of the iPhone app's
// App/BrowserLink/BrowserLinkViews.swift.
//
// The site is the largest thing on the page, as on the sign-in sheet: it is what
// the owner checks against the KEY's screen. The six digits are the second: they
// are what the owner checks against the browser's popup.
package io.favillakey.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.favillakey.protocol.BrowserLink
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Sample pages only (no KEY, no relay). */
object BrowserLinkSample {
    fun apply(m: AppModel, name: String) {
        val b = "79be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798".chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val e = "c6047f9441ed7d6d3045406e95c07cd85c778e4b8cef3ca7abac09b95c709ee5".chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val secret = ByteArray(32).also { it[31] = 3 }
        fun job(op: Int, trust: BrowserLink.Trust, phase: BrowserLinkJob.Phase): BrowserLinkJob {
            val f = BrowserLink.Fields(op, b, e, System.currentTimeMillis() / 1000, listOf("nos.lol", "relay.damus.io"), "Chrome on Windows", "eessplatform.eess.gov.au", "accounts@example.com")
            return BrowserLinkJob(m.appContext, m.scope, f, trust, BrowserLink.Session(f, secret)).also { it.phase = phase; it.helloTook = true }
        }
        when (name) {
            "vault-link-browsers" -> m.browsersShown = true
            "vault-link-pair" -> { m.linkShown = true; m.linkJob = job(1, BrowserLink.Trust.FIRST, BrowserLinkJob.Phase.Pairing) }
            "vault-link-warn" -> { m.linkShown = true; m.linkJob = job(3, BrowserLink.Trust.UNKNOWN, BrowserLinkJob.Phase.Pairing) }
            "vault-link-filled" -> { m.linkShown = true; m.linkJob = job(1, BrowserLink.Trust.KNOWN, BrowserLinkJob.Phase.Filled(2)) }
            "vault-link-pages" -> { m.linkShown = true; m.linkJob = job(4, BrowserLink.Trust.KNOWN, BrowserLinkJob.Phase.OnKey("The page asks for your password. The KEY shows eessplatform.eess.gov.au. Press ENTER there.")).also { it.asking = "login"; it.answered = 1 } }
            "vault-link-pages-wait" -> { m.linkShown = true; m.linkJob = job(4, BrowserLink.Trust.KNOWN, BrowserLinkJob.Phase.Waiting("The browser filled 1 box on the page.")).also { it.answered = 1 } }
            else -> { m.linkShown = true; m.linkJob = job(1, BrowserLink.Trust.KNOWN, BrowserLinkJob.Phase.OnKey("The KEY shows NEW ENTRY for eess.gov.au. Hold ENTER there to save it.")) }
        }
    }
}

@Composable
private fun CloseRow(label: String, onClick: () -> Unit) {
    val c = Brand.c
    Row(Modifier.padding(vertical = 14.dp)) {
        Text(label, style = Brand.font(15, FontWeight.SemiBold), color = c.brass,
            modifier = Modifier.clip(RoundedCornerShape(50)).border(1.dp, c.line, RoundedCornerShape(50)).clickable(onClick = onClick).padding(horizontal = 18.dp, vertical = 12.dp))
    }
}

/** VAULT > Computers > Sign in on a computer. */
@Composable
fun BrowserLinkScreen(m: AppModel) {
    val c = Brand.c
    val job = m.linkJob
    val refused = m.linkRefused
    if (job != null) { BrowserLinkRun(m, job); return }
    if (refused != null) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp)) {
            CloseRow("Close") { m.closeLink() }
            Text("QR not taken", style = Brand.headline, color = c.ink)
            Text(refused, style = Brand.body, color = c.grey, modifier = Modifier.padding(top = 12.dp, bottom = 24.dp))
            BrandButton("SCAN AGAIN") { m.linkAgain() }
        }
        return
    }
    BtcScanner(
        prompt = "On the computer: the Favilla button in the browser's toolbar, then Sign up with my KEY. Scan the QR code it shows. It works once and runs out after 2 minutes.",
        onCancel = { m.closeLink() },
        onResult = { s -> m.linkScanned((s as? Scanned.Text)?.text) },
    )
}

/** One run, from a good scan to "Filled". */
@Composable
fun BrowserLinkRun(m: AppModel, job: BrowserLinkJob) {
    val c = Brand.c
    val phase = job.phase
    val f = job.fields
    val browser = f.name.ifEmpty { "the browser" }
    val warning = phase is BrowserLinkJob.Phase.Pairing && job.trust != BrowserLink.Trust.FIRST
    val what = when (job.op) { BrowserLink.OP_CHANGE -> "Changing the password on"; BrowserLink.OP_FILL, BrowserLink.OP_PAGES -> "Signing in on"; else -> "New login on" }
    val headline = when (phase) {
        is BrowserLinkJob.Phase.Pairing -> if (warning) "Not a browser you have paired" else "Pair this browser?"
        is BrowserLinkJob.Phase.Connecting -> "Connecting to your KEY"
        is BrowserLinkJob.Phase.OnKey -> "Check your KEY"
        is BrowserLinkJob.Phase.Sending -> "Sending to the browser"
        is BrowserLinkJob.Phase.Sent -> "Sent to the browser"
        is BrowserLinkJob.Phase.Filled -> "Filled"
        is BrowserLinkJob.Phase.NotHeard -> "Sent"
        is BrowserLinkJob.Phase.Failed -> "Not done"
        is BrowserLinkJob.Phase.Waiting -> if (job.answered == 0 && phase.note.isEmpty()) "Waiting for the page" else "Waiting for the next page"
        is BrowserLinkJob.Phase.Ended -> "Finished"
    }.let { h -> if (job.paged && phase is BrowserLinkJob.Phase.OnKey) BrowserLinkPages.asks(job.asking) else h }
    // Finished or stopped: the page goes by itself, after long enough to read the line. If it was opened
    // from the phone's camera the app also steps back, so the owner is where they came from.
    val activity = androidx.compose.ui.platform.LocalContext.current as? android.app.Activity
    androidx.compose.runtime.LaunchedEffect(job.autoClose) {
        if (job.autoClose && m.demo == null) {
            kotlinx.coroutines.delay(2500)
            val outside = m.linkOutside
            m.closeLink()
            if (outside) activity?.moveTaskToBack(true)
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        CloseRow("Close") { m.closeLink() }
        if (m.linkKept) Card {
            Text("A browser link is already open", style = Brand.font(15, FontWeight.SemiBold), color = c.ink)
            Text("This one is kept and the new QR was not taken. Finish or close this one, then scan the new QR.", style = Brand.body, color = c.grey, modifier = Modifier.padding(top = 6.dp, bottom = 12.dp))
            BrandButton("OK", filled = false) { m.linkKept = false }
        }
        Text(headline, style = Brand.headline, color = if (warning) c.danger else c.ink)
        Card {
            SectionLabel(what, color = c.grey)
            // A long host name is set smaller so it is not broken inside its last part: it is what the owner checks against the KEY.
            Text(f.site, style = Brand.font(if (f.site.length > 34) 17 else if (f.site.length > 20) 22 else 30, FontWeight.Bold), color = c.ink, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
            Text(if (f.user.isEmpty()) "The page gave no username" else "as ${f.user}", style = Brand.body, color = c.grey, modifier = Modifier.padding(top = 4.dp))
            Text("in $browser", style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 2.dp))
        }
        if (phase is BrowserLinkJob.Phase.Pairing) {
            if (!warning) {
                // The first browser: said plainly, the code shown, the owner says the two match.
                CodeCard(job)
                Text("This phone has not seen this browser before. Pairing lets it answer this browser's QR codes without asking again.", style = Brand.body, color = c.ink)
                Text("Only pair from a QR you opened yourself from the Favilla button in the browser's toolbar. A web page can draw a QR that looks the same.", style = Brand.small, color = c.grey)
                BrandButton("THE CODES MATCH: PAIR") { job.pairAndGo() }
                BrandButton("THEY DON'T MATCH", filled = false) { job.refuse() }
            } else {
                // A browser key this phone does not know, or a saved password asked for by a browser not paired yet:
                // a warning, with the safe choice first and the way on behind typing the popup's code.
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).border(1.5.dp, c.danger, RoundedCornerShape(16.dp)).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(if (job.op == BrowserLink.OP_FILL) "It is asking for a saved password" else if (job.paged) "It can ask for a saved password" else "This QR is not from a paired browser", style = Brand.font(16, FontWeight.SemiBold), color = c.ink)
                    Text("A web page can draw a QR that looks like Favilla's, but it cannot sign one as a browser you have paired. If you did not just open this QR from the Favilla button in the toolbar of a browser you are setting up, stop.", style = Brand.body, color = c.ink)
                    val names = BrowserStore.browsers.joinToString(", ") { it.name }
                    Text("Paired on this phone: " + names.ifEmpty { "none yet" } + ".", style = Brand.small, color = c.grey)
                }
                BrandButton("STOP") { job.refuse() }
                var typed by remember { mutableStateOf("") }
                val digits = typed.filter { it in '0'..'9' }
                SectionLabel("To pair this browser", color = c.grey, modifier = Modifier.padding(top = 6.dp))
                Text("Type the six digits the browser's popup shows. They are not shown here.", style = Brand.small, color = c.grey)
                Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.card).padding(horizontal = 14.dp, vertical = 14.dp)) {
                    if (typed.isEmpty()) Text("000 000", style = Brand.font(24, FontWeight.Bold), color = c.faint)
                    BasicTextField(
                        typed, { v -> typed = v.filter { it in '0'..'9' || it == ' ' }.take(7) }, singleLine = true,
                        textStyle = Brand.font(24, FontWeight.Bold).copy(color = c.ink), cursorBrush = SolidColor(c.brass),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (digits.length == 6 && digits != job.code)
                    Text("Those are not this session's digits. If the popup shows them, this QR did not come from it: stop.", style = Brand.small, color = c.danger)
                BrandButton("PAIR AND GO ON", filled = false, enabled = digits == job.code) { job.pairAndGo() }
            }
        } else {
            CodeCard(job)
            if (phase is BrowserLinkJob.Phase.Failed) {
                Text(phase.why, style = Brand.body, color = c.ink)
                Text("The browser was told, if a relay could be reached. Nothing is kept on this phone.", style = Brand.small, color = c.grey)
                BrandButton("SCAN A NEW QR") { m.linkAgain() }
            } else if (job.paged) {
                // Page by page (op 4): what is asked now, waiting for the next page in between, and Stop all the time.
                when (phase) {
                    is BrowserLinkJob.Phase.OnKey -> AskingCard(phase.ask + " The browser is waiting.")
                    is BrowserLinkJob.Phase.Ended -> {
                        Text(phase.why, style = Brand.body, color = c.ink)
                        if (job.autoClose) Text("This page closes by itself.", style = Brand.small, color = c.grey)
                        BrandButton("DONE") { m.closeLink() }
                    }
                    else -> {
                        val note = (phase as? BrowserLinkJob.Phase.Waiting)?.note ?: ""
                        Card {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                                Spinner(24.dp)
                                Column {
                                    Text(if (job.answered == 0 && note.isEmpty()) "Waiting for the browser to ask" else "Waiting for the next page", style = Brand.font(15, FontWeight.SemiBold), color = c.ink)
                                    if (note.isNotEmpty()) Text(note, style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 4.dp))
                                }
                            }
                        }
                        Text("Go on in the browser. Each page asks your KEY again, one ENTER a page, so no password waits in the browser between pages.", style = Brand.small, color = c.grey)
                    }
                }
                if (phase !is BrowserLinkJob.Phase.Ended) {
                    Text("Keep Favilla open on this page until you are signed in. If you leave it, a page the browser asks for meanwhile can be missed: come back, press STOP and make a new QR. The session ends by itself five minutes after the QR was made.", style = Brand.small, color = c.grey)
                    BrandButton("STOP", filled = false) { job.stop() }
                }
            } else {
                val cur = when (phase) {
                    is BrowserLinkJob.Phase.Connecting -> 1
                    is BrowserLinkJob.Phase.OnKey -> 2
                    is BrowserLinkJob.Phase.Sending -> 3
                    is BrowserLinkJob.Phase.Sent, is BrowserLinkJob.Phase.NotHeard -> 4
                    is BrowserLinkJob.Phase.Filled -> 5
                    else -> 0
                }
                val third = when (job.op) {
                    BrowserLink.OP_CHANGE -> "Two presses on the KEY: ENTER, then hold ENTER"
                    BrowserLink.OP_FILL -> "Check the site on the KEY, press ENTER"
                    else -> "Check the site on the KEY, hold ENTER"
                }
                Column {
                    for ((i, t) in listOf("The browser shows the same code", "Connected to your KEY", third, "Sent to the browser, encrypted", "The browser fills the page").withIndex())
                        StepRow(t, if (i < cur) StepState.Done else if (i == cur) StepState.Doing else StepState.Waiting)
                }
                when (phase) {
                    is BrowserLinkJob.Phase.Connecting -> Text("Keep the KEY on, in VAULT mode with its VAULT PIN in, and near this phone. The browser is waiting and shows the code.", style = Brand.small, color = c.grey)
                    is BrowserLinkJob.Phase.OnKey -> AskingCard(phase.ask + " The browser is waiting.")
                    is BrowserLinkJob.Phase.Sending -> Text("The KEY has answered. The answer is going to the browser, encrypted for it alone.", style = Brand.small, color = c.grey)
                    is BrowserLinkJob.Phase.Sent -> Text("The browser has the answer and is filling the page. This phone waits for it to say so.", style = Brand.small, color = c.grey)
                    is BrowserLinkJob.Phase.Filled -> {
                        Text(
                            if (phase.boxes == 0) "The browser got the answer but found no box to fill on the page. Open the page's form and make a new QR."
                            else "The browser filled ${phase.boxes} box${if (phase.boxes == 1) "" else "es"} on the page. Nothing is kept on this phone or in the browser." + (if (job.op == BrowserLink.OP_FILL) "" else " The login is saved on your KEY."),
                            style = Brand.body, color = c.ink,
                        )
                        BrandButton("DONE") { m.closeLink() }
                    }
                    is BrowserLinkJob.Phase.NotHeard -> {
                        Text("The answer was sent, but the browser has not said it filled the page. Look at the page: if the boxes are empty, make a new QR and choose Sign in." + (if (job.op == BrowserLink.OP_FILL) "" else " The new password is saved on your KEY."), style = Brand.body, color = c.ink)
                        BrandButton("DONE") { m.closeLink() }
                    }
                    else -> {}
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

/** The six digits, as large as the site's name: the popup shows the same. */
@Composable
private fun CodeCard(job: BrowserLinkJob) {
    val c = Brand.c
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).border(1.dp, c.brass.copy(alpha = 0.5f), RoundedCornerShape(16.dp)).padding(16.dp)) {
        SectionLabel("Code", color = c.grey)
        Text(job.code.take(3) + " " + job.code.takeLast(3), style = Brand.font(30, FontWeight.Bold), color = c.brass, modifier = Modifier.padding(top = 4.dp))
        Text(
            if (job.helloTook == false) "The browser could not be reached to show its code."
            else "The browser's popup shows the same six digits. If it shows others, close this and do not press ENTER on the KEY.",
            style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 4.dp),
        )
    }
}

/** VAULT > Computers > Paired browsers. */
@Composable
fun BrowsersScreen(m: AppModel) {
    val c = Brand.c
    var forgetting by remember { mutableStateOf<BrowserLink.Browser?>(null) }
    val list = BrowserStore.browsers
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp)) {
        CloseRow("Back") { m.browsersShown = false }
        Text("Paired browsers", style = Brand.headline, color = c.ink)
        Spacer(Modifier.height(16.dp))
        if (list.isEmpty()) Card {
            Text("No browser is paired yet.", style = Brand.body, color = c.ink)
            Text("A browser is paired the first time you scan its QR: VAULT, Computers, Sign in on a computer.", style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 6.dp))
        } else Card(padding = 0.dp) {
            for ((i, b) in list.withIndex()) {
                if (i > 0) Hairline()
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(b.name, style = Brand.font(16, FontWeight.SemiBold), color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val on = SimpleDateFormat("d MMM yyyy", Locale.forLanguageTag("en-AU")).format(Date(b.pairedAt * 1000))
                        Text("Paired $on · key ${b.key.take(8)}", style = Brand.small, color = c.grey, maxLines = 1)
                        if (forgetting?.key == b.key) Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("Forget it", style = Brand.font(14, FontWeight.SemiBold), color = c.danger,
                                modifier = Modifier.clip(RoundedCornerShape(50)).border(1.dp, c.danger, RoundedCornerShape(50)).clickable { BrowserStore.forget(b); forgetting = null }.padding(horizontal = 14.dp, vertical = 9.dp))
                            Text("Keep it", style = Brand.font(14, FontWeight.SemiBold), color = c.grey,
                                modifier = Modifier.clip(RoundedCornerShape(50)).border(1.dp, c.line, RoundedCornerShape(50)).clickable { forgetting = null }.padding(horizontal = 14.dp, vertical = 9.dp))
                        }
                    }
                    if (forgetting?.key != b.key)
                        Text("Forget", style = Brand.font(14, FontWeight.SemiBold), color = c.danger, modifier = Modifier.clickable { forgetting = b }.padding(horizontal = 8.dp, vertical = 12.dp))
                }
            }
        }
        Text(
            "A paired browser's QR codes are answered without the pairing question; the six digits and the KEY's ENTER are still asked every time. This phone keeps a browser's public key, its name and the date. It never keeps a site, a username or a password from a run. Forgetting a browser means its next QR is treated as unknown.",
            style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 16.dp, bottom = 28.dp),
        )
    }
}

/** Page by page (op 4): what the page in front of the owner asks for, in the owner's words. */
object BrowserLinkPages {
    fun asks(what: String?): String = when (what) {
        "user" -> "The page asks for your username"
        "login" -> "The page asks for your password"
        "code" -> "The page asks for a one-time code"
        "new" -> "The page asks for a new password"
        "change" -> "The page asks to change the password"
        else -> "Check your KEY"
    }
}
