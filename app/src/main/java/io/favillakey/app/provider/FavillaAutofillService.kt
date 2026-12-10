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
        const val CODE_IDS = "codeIds"
        const val SITE = "site"
        const val CALLER = "caller"
        const val USER_ID = "userId"
        const val PASS_ID = "passId"

        /** The two boxes of a sign-in form, and the page's address if the form is a web page. */
        class Form(var user: AutofillId? = null, var pass: AutofillId? = null, var domain: String? = null) {
            /** The box for a one-time code, or the row of single-digit boxes some pages use, in order. */
            val codes = ArrayList<AutofillId>()
        }

        private val codeWords = listOf("otp", "totp", "2fa", "twofa", "twofactor", "two-factor", "two_factor", "mfa", "onetime", "one-time", "one_time", "verification", "authcode", "auth-code", "auth_code", "securitycode", "security-code", "security_code")

        /** Is this a box for a one-time code? By what the page or app says about it, never by guessing from digits alone. */
        private fun isCode(n: AssistStructure.ViewNode): Boolean {
            if (n.autofillHints?.any { h -> h.contains("otp", ignoreCase = true) || h.contains("one-time", ignoreCase = true) || h.contains("onetime", ignoreCase = true) } == true) return true
            val html = n.htmlInfo
            val attrs = if (html != null && html.tag.equals("input", ignoreCase = true)) html.attributes else null
            fun attr(name: String) = attrs?.firstOrNull { it.first.equals(name, ignoreCase = true) }?.second.orEmpty().lowercase()
            if (attr("autocomplete").contains("one-time-code")) return true
            val named = (attr("name") + " " + attr("id") + " " + n.idEntry.orEmpty() + " " + n.hint.orEmpty()).lowercase()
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
        fun read(structure: AssistStructure): Form {
            val f = Form()
            var lastText: AutofillId? = null
            var hinted: AutofillId? = null
            fun walk(n: AssistStructure.ViewNode) {
                if (f.domain == null && !n.webDomain.isNullOrEmpty()) f.domain = n.webDomain
                val id = n.autofillId
                if (id != null && n.autofillType == View.AUTOFILL_TYPE_TEXT && n.visibility == View.VISIBLE) {
                    if (isPassword(n)) {
                        if (f.pass == null) { f.pass = id; if (f.user == null) f.user = hinted ?: lastText }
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
            if (form.pass == null && form.user == null && form.codes.isEmpty()) { callback.onSuccess(null); return }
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
