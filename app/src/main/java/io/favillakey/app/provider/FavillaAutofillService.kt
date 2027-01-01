// FavillaAutofillService.kt - Favilla in Android's Autofill, so an ordinary password box in Chrome or in an app
// offers "Favilla KEY", as the iPhone's AutoFill does (10 Dec 2026, the owner: "the same way it does on iphone").
// Credential Manager (FavillaCredentialService) only serves apps that ask through it; most sign-in pages and apps
// still use Autofill, which is this.
//
// Like the credential service, this only says "Favilla can fill this": one row, no account list, nothing asked of
// the KEY. The row opens SheetActivity, which asks the KEY, and the login goes from the sheet straight into the
// two boxes. The app keeps nothing.
//
// Which site: a page's address is taken only from a browser on the published list of browsers allowed to speak
// for a page (assets/privileged-apps.json, the same list as for passkeys), checked by its signing certificate,
// because any app can claim any address in what it tells Autofill. Any other app is asked about by its own
// package name, never by an address it names.
//
// NOT RUN ON A PHONE YET.
package io.favillakey.app.provider

import android.app.PendingIntent
import android.app.assist.AssistStructure
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.CancellationSignal
import android.service.autofill.AutofillService
import android.service.autofill.Dataset
import android.service.autofill.FillCallback
import android.service.autofill.FillRequest
import android.service.autofill.FillResponse
import android.service.autofill.SaveCallback
import android.service.autofill.SaveRequest
import android.text.InputType
import android.view.View
import android.view.autofill.AutofillId
import android.widget.RemoteViews
import io.favillakey.app.KeyClient
import io.favillakey.app.R
import io.favillakey.app.Store
import io.favillakey.protocol.Sites
import org.json.JSONObject
import java.security.MessageDigest

class FavillaAutofillService : AutofillService() {
    companion object {
        const val FILL = "io.favillakey.app.AUTOFILL"
        const val CODE = "io.favillakey.app.AUTOFILL_CODE"
        const val BUNKER = "io.favillakey.app.AUTOFILL_BUNKER"
        const val BOX_ID = "boxId"
        const val CODE_IDS = "codeIds"
        const val SITE = "site"
        const val CALLER = "caller"
        const val USER_ID = "userId"
        const val PASS_ID = "passId"

        /** The two boxes of a sign-in form, and the page's address if the form is a web page. */
        class Form(var user: AutofillId? = null, var pass: AutofillId? = null, var domain: String? = null) {
            /** The box for a one-time code, or the row of single-digit boxes some pages use, in order. */
            val codes = ArrayList<AutofillId>()
            /** A box that says it takes a bunker:// link (another Nostr app's sign-in page; firmware issue #189). */
            var bunker: AutofillId? = null
            /** Every visible text box as the page describes it (attributes only, never what was typed), for the log. */
            val seen = ArrayList<String>()
        }

        private val codeWords = listOf("otp", "totp", "2fa", "twofa", "twofactor", "two-factor", "two_factor", "mfa", "onetime", "one-time", "one_time", "verification", "authcode", "auth-code", "auth_code", "securitycode", "security-code", "security_code", "authentication", "authenticator", "token")

        /** An html attribute of an input box as the page wrote it, or "" (also "" for a box that is not a web page's). */
        private fun htmlAttr(n: AssistStructure.ViewNode, name: String): String {
            val html = n.htmlInfo ?: return ""
            if (!html.tag.equals("input", ignoreCase = true)) return ""
            return html.attributes?.firstOrNull { it.first.equals(name, ignoreCase = true) }?.second.orEmpty()
        }

        /** Does this box take one character only? The single boxes of a code some pages draw, with nothing else marking them. */
        private fun oneChar(n: AssistStructure.ViewNode): Boolean = n.maxTextLength == 1 || htmlAttr(n, "maxlength").trim() == "1"

        /** One box for the log: what the page says about it. Never its text. */
        private fun describe(n: AssistStructure.ViewNode): String {
            fun clean(v: String) = v.replace(Regex("[\\[\\]\\r\\n]"), " ").take(40)
            val max = htmlAttr(n, "maxlength").ifEmpty { if (n.maxTextLength >= 0) n.maxTextLength.toString() else "" }
            return "name=" + clean(htmlAttr(n, "name")) + " id=" + clean(htmlAttr(n, "id").ifEmpty { n.idEntry.orEmpty() }) +
                " autocomplete=" + clean(htmlAttr(n, "autocomplete")) + " inputmode=" + clean(htmlAttr(n, "inputmode")) +
                " maxlength=" + clean(max) + " placeholder=" + clean(htmlAttr(n, "placeholder").ifEmpty { n.hint.orEmpty() })
        }

        /** Is this a box for a one-time code? By what the page or app says about it, never by guessing from digits alone. */
        private fun isCode(n: AssistStructure.ViewNode): Boolean {
            if (n.autofillHints?.any { h -> h.contains("otp", ignoreCase = true) || h.contains("one-time", ignoreCase = true) || h.contains("onetime", ignoreCase = true) } == true) return true
            val html = n.htmlInfo
            val attrs = if (html != null && html.tag.equals("input", ignoreCase = true)) html.attributes else null
            fun attr(name: String) = attrs?.firstOrNull { it.first.equals(name, ignoreCase = true) }?.second.orEmpty().lowercase()
            if (attr("autocomplete").contains("one-time-code")) return true
            val named = (attr("name") + " " + attr("id") + " " + attr("placeholder") + " " + attr("aria-label") + " " + attr("title") + " " + attr("label") +
                " " + n.idEntry.orEmpty() + " " + n.hint.orEmpty()).lowercase()
            return codeWords.any { named.contains(it) }
        }

        private fun isPassword(n: AssistStructure.ViewNode): Boolean {
            if (n.autofillHints?.any { it.contains("password", ignoreCase = true) } == true) return true
            val html = n.htmlInfo
            if (html != null && html.tag.equals("input", ignoreCase = true)) {
                val type = html.attributes?.firstOrNull { it.first.equals("type", ignoreCase = true) }?.second
                if (type.equals("password", ignoreCase = true)) return true
            }
            val v = n.inputType and InputType.TYPE_MASK_VARIATION
            val text = (n.inputType and InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_TEXT
            return text && (v == InputType.TYPE_TEXT_VARIATION_PASSWORD || v == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD)
        }

        private fun isUser(n: AssistStructure.ViewNode): Boolean {
            if (n.autofillHints?.any { h -> listOf("username", "email").any { h.contains(it, ignoreCase = true) } } == true) return true
            val html = n.htmlInfo ?: return false
            if (!html.tag.equals("input", ignoreCase = true)) return false
            val attrs = html.attributes ?: return false
            fun attr(name: String) = attrs.firstOrNull { it.first.equals(name, ignoreCase = true) }?.second.orEmpty().lowercase()
            if (attr("type") == "email") return true
            if (attr("autocomplete").let { it.contains("username") || it.contains("email") }) return true
            val named = attr("name") + " " + attr("id")
            return listOf("user", "email", "login").any { named.contains(it) }
        }

        /** Walk the screen for a password box, the name box before it, and the page's address. */
        /** What a text box says of itself (never what was typed): does it take a bunker link? */
        private fun isBunker(n: AssistStructure.ViewNode): Boolean {
            val named = listOf("name", "id", "placeholder", "aria-label", "title", "label").joinToString(" ") { htmlAttr(n, it) } +
                " " + n.idEntry.orEmpty() + " " + n.hint.orEmpty()
            return io.favillakey.protocol.BunkerLink.isBox(named)
        }

        fun read(structure: AssistStructure): Form {
            val f = Form()
            var lastText: AutofillId? = null
            var hinted: AutofillId? = null
            val boxes = ArrayList<Pair<AutofillId, Boolean>>()      // every visible text box in order, and whether it takes one character
            fun walk(n: AssistStructure.ViewNode) {
                if (f.domain == null && !n.webDomain.isNullOrEmpty()) f.domain = n.webDomain
                val id = n.autofillId
                if (id != null && n.autofillType == View.AUTOFILL_TYPE_TEXT && n.visibility == View.VISIBLE) {
                    boxes.add(Pair(id, oneChar(n)))
                    f.seen.add(describe(n))
                    if (isPassword(n)) {
                        if (f.pass == null) { f.pass = id; if (f.user == null) f.user = hinted ?: lastText }
                    } else if (isBunker(n)) {
                        if (f.bunker == null) f.bunker = id
                    } else if (isCode(n)) {
                        if (f.codes.size < 8) f.codes.add(id)
                    } else {
                        if (isUser(n) && hinted == null) hinted = id
                        if (f.pass == null) lastText = id
                    }
                }
                for (i in 0 until n.childCount) walk(n.getChildAt(i))
            }
            for (w in 0 until structure.windowNodeCount) walk(structure.getWindowNodeAt(w).rootViewNode)
            // A code drawn as 6 to 8 boxes of one character each, with nothing marking them (10 Dec 2026): on a page
            // with no password box, the first such run is the code's boxes, in order. Also taken when the page marked
            // only some boxes of that run, so that the code is never put whole into a box that holds one character.
            if (f.pass == null) {
                var i = 0
                while (i < boxes.size) {
                    var j = i
                    while (j < boxes.size && boxes[j].second) j++
                    if (j - i in 6..8) {
                        val run = boxes.subList(i, j).map { it.first }
                        if (f.codes.isEmpty() || (f.codes.size < run.size && run.containsAll(f.codes))) {
                            f.codes.clear(); f.codes.addAll(run)
                            hinted?.let { h -> if (run.contains(h)) hinted = null }
                        }
                        break
                    }
                    i = if (j == i) i + 1 else j
                }
            }
            if (f.pass == null) f.user = hinted          // a page that asks for the name first
            return f
        }

        /** Is this package a browser on the published list, signed with one of the certificates the list names? */
        fun trustedBrowser(ctx: Context, pkg: String): Boolean = try {
            val list = ctx.assets.open("privileged-apps.json").bufferedReader().use { it.readText() }
            val apps = JSONObject(list).getJSONArray("apps")
            val wanted = HashSet<String>()
            for (i in 0 until apps.length()) {
                val info = apps.getJSONObject(i).optJSONObject("info") ?: continue
                if (info.optString("package_name") != pkg) continue
                val sigs = info.optJSONArray("signatures") ?: continue
                for (k in 0 until sigs.length()) wanted.add(sigs.getJSONObject(k).optString("cert_fingerprint_sha256").uppercase())
            }
            if (wanted.isEmpty()) false else {
                val signing = ctx.packageManager.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo
                val certs = if (signing == null) emptyArray<android.content.pm.Signature>() else if (signing.hasMultipleSigners()) signing.apkContentsSigners else signing.signingCertificateHistory
                certs.any { c ->
                    val print = MessageDigest.getInstance("SHA-256").digest(c.toByteArray()).joinToString(":") { "%02X".format(it) }
                    print in wanted
                }
            }
        } catch (e: Exception) { false }
    }

    private var code = 1000

    override fun onFillRequest(request: FillRequest, cancellationSignal: CancellationSignal, callback: FillCallback) {
        try {
            Store.init(this)
            val structure = request.fillContexts.lastOrNull()?.structure
            val pkg = structure?.activityComponent?.packageName
            if (structure == null || pkg == null || pkg == packageName || !Store.isPaired) { callback.onSuccess(null); return }
            val form = read(structure)
            // One line a request, for a site that is not recognised: what each text box says of itself, never a typed value.
            // A bunker link is only offered where signing for other apps is (a test build, for now).
            if (!io.favillakey.app.Parked.SIGN_FOR_OTHER_APPS) form.bunker = null
            KeyClient.log("autofill: $pkg, ${form.seen.size} text boxes, ${form.codes.size} code, password ${if (form.pass != null) "yes" else "no"}${if (form.bunker != null) ", a bunker link box" else ""}" +
                form.seen.take(12).joinToString("") { " [$it]" } + if (form.seen.size > 12) " +${form.seen.size - 12} more" else "")
            if (form.pass == null && form.user == null && form.codes.isEmpty() && form.bunker == null) { callback.onSuccess(null); return }
            // A page's address counts only from a browser Favilla can check; otherwise the app is asked about as itself.
            val domain = form.domain
            val site = if (domain != null && trustedBrowser(this, pkg)) Sites.host(domain) else (Sites.fromPackage(pkg) ?: pkg)
            val label = try { packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString() } catch (e: Exception) { pkg }

            val response = FillResponse.Builder()
            if (form.codes.isNotEmpty()) {
                // A one-time code: its own row under the code box, which opens the sheet for the code.
                val openCode = Intent(this, SheetActivity::class.java).setAction(CODE).setPackage(packageName)
                    .putExtra(SITE, site).putExtra(CALLER, label).putParcelableArrayListExtra(CODE_IDS, form.codes)
                val codeSender = PendingIntent.getActivity(this, ++code, openCode, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_CANCEL_CURRENT).intentSender
                val codeRow = RemoteViews(packageName, R.layout.autofill_row)
                codeRow.setTextViewText(R.id.autofill_title, "Favilla KEY")
                codeRow.setTextViewText(R.id.autofill_sub, "One-time code for $site from the KEY")
                @Suppress("DEPRECATION")
                val codeData = Dataset.Builder(codeRow)
                @Suppress("DEPRECATION")
                run { for (id in form.codes) codeData.setValue(id, null) }
                codeData.setAuthentication(codeSender)
                response.addDataset(codeData.build())
            }
            form.bunker?.let { box ->
                // A box for a bunker link: its own row, which opens the sheet to make one on the KEY.
                // The name the KEY shows: a page's address from a browser Favilla can check, else the app's own
                // name as Android gives it. Never a guess from what the page says.
                val named = if (domain != null && trustedBrowser(this, pkg)) site else label
                val openLink = Intent(this, SheetActivity::class.java).setAction(BUNKER).setPackage(packageName)
                    .putExtra(SITE, named).putExtra(CALLER, label).putExtra(BOX_ID, box)
                val linkSender = PendingIntent.getActivity(this, ++code, openLink, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_CANCEL_CURRENT).intentSender
                val linkRow = RemoteViews(packageName, R.layout.autofill_row)
                linkRow.setTextViewText(R.id.autofill_title, "Favilla KEY")
                linkRow.setTextViewText(R.id.autofill_sub, io.favillakey.protocol.BunkerLink.Words.ROW)
                @Suppress("DEPRECATION")
                val linkData = Dataset.Builder(linkRow)
                @Suppress("DEPRECATION")
                run { linkData.setValue(box, null) }
                linkData.setAuthentication(linkSender)
                response.addDataset(linkData.build())
            }
            if (form.pass == null && form.user == null) { callback.onSuccess(response.build()); return }

            val open = Intent(this, SheetActivity::class.java).setAction(FILL).setPackage(packageName)
                .putExtra(SITE, site).putExtra(CALLER, label).putExtra(USER_ID, form.user).putExtra(PASS_ID, form.pass)
            val sender = PendingIntent.getActivity(this, ++code, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_CANCEL_CURRENT).intentSender

            val row = RemoteViews(packageName, R.layout.autofill_row)
            row.setTextViewText(R.id.autofill_title, "Favilla KEY")
            row.setTextViewText(R.id.autofill_sub, "Sign in to $site with a press on the KEY")
            @Suppress("DEPRECATION")
            val data = Dataset.Builder(row)
            // No values here: the boxes are named so the row shows under them, and the login comes from the sheet.
            @Suppress("DEPRECATION")
            run {
                form.pass?.let { data.setValue(it, null) }
                form.user?.let { data.setValue(it, null) }
            }
            data.setAuthentication(sender)
            callback.onSuccess(response.addDataset(data.build()).build())
        } catch (e: Exception) {
            KeyClient.log("autofill: $e")
            callback.onSuccess(null)
        }
    }

    /** Favilla never asks Autofill to save: a new password is made and saved on the KEY from the app. */
    override fun onSaveRequest(request: SaveRequest, callback: SaveCallback) { callback.onSuccess() }
}
