package io.favillakey.app

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.favillakey.app.provider.FavillaCredentialService
import io.favillakey.protocol.KeyMenu

/**
 * Asking to turn AutoFill on (firmware issue #176, 29 Dec 2026) = the iPhone app's App/AutoFillAsk.swift.
 *
 * Up to three things on Android, in this order: the password service, passkeys, and Chrome's own switch.
 * The state is read from the phone each time the app comes to the front (MainActivity.onResume) and never
 * remembered: the owner may turn one off, and a reinstall clears them.
 *
 * Chrome: its page is opened with the intent Chrome publishes for it. Its state is asked of Chrome's own
 * content provider WITHOUT the READ_USER_DICTIONARY permission Chrome's notes name, since that is a
 * permission a buyer would see on a password app. If Chrome answers anyway the row has a tick; if it does
 * not, the row only opens Chrome's page and says nothing of the state.
 */
object AutoFillState {
    private const val CHROME = "com.android.chrome"

    var passwords by mutableStateOf(true)
    var passkeys by mutableStateOf(true)
    /** Chrome is on the phone and has the page to open. */
    var chromeThere by mutableStateOf(false)
    /** Chrome's switch, when Chrome says; null when it does not. */
    var chromeOn by mutableStateOf<Boolean?>(null)
    /** Chrome's page was opened from here since the app came up (only used when Chrome does not say). */
    var chromeOpened by mutableStateOf(false)
    /** Read at least once. */
    var read by mutableStateOf(false)

    /** Something the phone says is off. Chrome counts only when Chrome itself says it is off. */
    val off: Boolean get() = read && (!passwords || !passkeys || (chromeThere && chromeOn == false))
    /** Worth showing the page after pairing: something is off, or Chrome is there and cannot say. */
    val toAsk: Boolean get() = off || (read && chromeThere && chromeOn == null && !chromeOpened)

    fun refresh(ctx: Context) {
        Demo.mode?.let { d ->
            // Sample runs: these two show it part done; every other one shows it on, so no other page gains a row.
            val sample = d == "pair-autofill" || d == "vault-autofill-off"
            passwords = true; passkeys = !sample; chromeThere = sample; chromeOn = if (sample) false else null; read = true
            return
        }
        passwords = try { ctx.getSystemService(android.view.autofill.AutofillManager::class.java)?.hasEnabledAutofillServices() == true } catch (e: Exception) { false }
        passkeys = try {
            ctx.getSystemService(android.credentials.CredentialManager::class.java)
                ?.isEnabledCredentialProviderService(android.content.ComponentName(ctx, FavillaCredentialService::class.java)) == true
        } catch (e: Exception) { false }
        chromeThere = try { chromeIntent().resolveActivity(ctx.packageManager) != null } catch (e: Exception) { false }
        chromeOn = if (chromeThere) chromeState(ctx) else null
        read = true
    }

    private fun chromeIntent(): Intent = Intent(Intent.ACTION_APPLICATION_PREFERENCES)
        .addCategory(Intent.CATEGORY_DEFAULT).addCategory(Intent.CATEGORY_APP_BROWSER).addCategory(Intent.CATEGORY_PREFERENCE)
        .setPackage(CHROME)

    private fun chromeState(ctx: Context): Boolean? = try {
        val uri = Uri.Builder().scheme(ContentResolver.SCHEME_CONTENT).authority("$CHROME.AutofillThirdPartyModeContentProvider").path("autofill_third_party_mode").build()
        ctx.contentResolver.query(uri, arrayOf("autofill_third_party_state"), null, null, null)?.use { c ->
            if (!c.moveToFirst()) null else { val i = c.getColumnIndex("autofill_third_party_state"); if (i < 0) null else c.getInt(i) != 0 }
        }
    } catch (e: Exception) { null }

    private fun start(ctx: Context, i: Intent) {
        try { ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        catch (e: Exception) { try { ctx.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e2: Exception) { } }
    }

    fun openPasswords(ctx: Context) = start(ctx, Intent(Settings.ACTION_REQUEST_SET_AUTOFILL_SERVICE, Uri.parse("package:" + ctx.packageName)))
    fun openPasskeys(ctx: Context) = start(ctx, Intent(Settings.ACTION_CREDENTIAL_PROVIDER, Uri.parse("package:" + ctx.packageName)))
    fun openChrome(ctx: Context) { chromeOpened = true; start(ctx, chromeIntent()) }

    /** Which of the three (0 passwords, 1 passkeys, 2 Chrome) are done. For Chrome, null when it cannot say. */
    fun done(i: Int): Boolean? = when (i) { 0 -> passwords; 1 -> passkeys; else -> chromeOn }

    /** The next thing the main button does, in order; null when nothing is left. */
    fun next(shown: List<Int>): Int? = shown.firstOrNull { i -> if (i == 2) (chromeOn == false || (chromeOn == null && !chromeOpened)) else done(i) == false }

    fun turnOn(ctx: Context, i: Int) { if (Demo.mode != null) return; when (i) { 0 -> openPasswords(ctx); 1 -> openPasskeys(ctx); else -> openChrome(ctx) } }
}

/** The last page of pairing, and the page the VAULT row opens: a short list with ticks, one main button, a quiet "Not now". */
@Composable
fun AutoFillAsk(onClose: () -> Unit) {
    val c = Brand.c
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val s = AutoFillState
    // Only what was still off when the page opened; each gets its tick as it is done.
    val shown = remember {
        if (Demo.mode != null) listOf(0, 1, 2)
        else listOf(0, 1, 2).filter { i -> if (i == 2) s.chromeThere && s.chromeOn != true else s.done(i) == false }
    }
    val items = KeyMenu.AutoFill.items(true)
    val next = s.next(shown)
    FullPage(onBack = onClose) {
        TopBar(left = { BackRound { onClose() } })
        Column(Modifier.weight(1f).padding(horizontal = 20.dp)) {
            Text(KeyMenu.AutoFill.TITLE, style = Simple.title, color = c.ink, modifier = Modifier.padding(top = 6.dp))
            Text(if (next == null) KeyMenu.AutoFill.done(true) else KeyMenu.AutoFill.LINE, style = Brand.font(16), color = c.grey, modifier = Modifier.padding(top = 8.dp))
            val shape = RoundedCornerShape(16.dp)
            Column(Modifier.padding(top = 20.dp).fillMaxWidth().clip(shape).background(c.card).border(1.dp, c.line, shape)) {
                shown.forEachIndexed { n, i ->
                    val done = s.done(i) == true
                    if (n > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 10.dp)
                            .semantics(mergeDescendants = true) { contentDescription = items[i].first + ". " + (if (done) "On" else items[i].second) },
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        if (done) MenuIcon("checkcircle", c.good, 24.dp)
                        else Box(Modifier.size(24.dp).padding(2.dp).border(2.dp, c.faint, RoundedCornerShape(50)))
                        Column(Modifier.weight(1f)) {
                            Text(items[i].first, style = Brand.font(17, FontWeight.SemiBold), color = c.ink)
                            Text(if (done) "On" else items[i].second, style = Brand.font(14), color = if (done) c.good else c.grey)
                        }
                    }
                }
            }
        }
        Column(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 16.dp)) {
            if (next == null) {
                BrandButton("DONE") { onClose() }
            } else {
                BrandButton(KeyMenu.AutoFill.TURN_ON) { s.turnOn(ctx, next) }
                Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(top = 4.dp).clickable { onClose() }, contentAlignment = Alignment.Center) {
                    Text(KeyMenu.AutoFill.NOT_NOW, style = Brand.font(15, FontWeight.SemiBold), color = c.grey)
                }
            }
        }
    }
}

/** The quiet row at the top of VAULT while AutoFill is off and the KEY is paired. */
@Composable
fun AutoFillRow(m: AppModel) {
    val c = Brand.c
    if (!AutoFillState.off || !m.paired || m.autofillPutAway) return
    val shape = RoundedCornerShape(14.dp)
    Row(
        Modifier.fillMaxWidth().clip(shape).background(c.card).border(1.dp, c.line, shape).padding(start = 14.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MenuIcon("password", c.brass, 20.dp)
        Text(KeyMenu.AutoFill.ROW_TITLE, style = Brand.font(16, FontWeight.SemiBold), color = c.ink, modifier = Modifier.weight(1f).padding(start = 12.dp))
        Box(Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(10.dp)).clickable { m.autofillAsk = true }.padding(horizontal = 10.dp), contentAlignment = Alignment.Center) {
            Text(KeyMenu.AutoFill.TURN_ON, style = Brand.font(14, FontWeight.SemiBold), color = c.brass)
        }
        Box(Modifier.size(width = 40.dp, height = 48.dp).clip(RoundedCornerShape(10.dp)).clickable { m.putAutofillAway() }.semantics { contentDescription = KeyMenu.AutoFill.ROW_HIDE }, contentAlignment = Alignment.Center) {
            Text("\u2715", style = Brand.font(14, FontWeight.SemiBold), color = c.grey)
        }
    }
}
