// NostrSignProvider.kt - the background way in for other Nostr apps (NIP-55's
// content resolver; firmware issue #181): an app that is already allowed asks
// here first, and only when this answers nothing does it open the sheet.
// So a signature the KEY gives by itself needs no page at all.
//
// content://io.favillakey.app.<TYPE>, the arguments [payload, pubkey,
// current_user] (in selectionArgs; older apps put them in the projection).
// Answers: a row with `result` (and `event` for a signature); a row with
// `rejected` when the app must not fall back to the sheet; null when it may.
//
// The caller is the package Android names for the Binder call and its one
// signing certificate, matched to the record the sheet made. An unknown
// caller gets null. Nothing of a request is logged or kept.
//
// DISABLED in the manifest until the owner turns "Sign for other apps" on.
// NOT RUN ON A PHONE YET (written 30 Dec 2026).
package io.favillakey.app

import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import io.favillakey.protocol.KeyAway
import io.favillakey.protocol.Nip55
import io.favillakey.protocol.SignTurns
import io.favillakey.protocol.hex
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.security.MessageDigest

class NostrSignProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    private fun rejected(): Cursor = MatrixCursor(arrayOf("rejected")).apply { addRow(arrayOf("true")) }
    private fun row(result: String, event: String? = null): Cursor =
        MatrixCursor(arrayOf("result", "signature", "event")).apply { addRow(arrayOf(result, result, event)) }

    /** Who is asking: the package Android names for this call, checked against the calling uid, and its
     *  one signing certificate. Null: nobody we can name. */
    private fun caller(): Nip55.Caller? {
        val ctx = context ?: return null
        val pkg = callingPackage ?: return null
        return try {
            val pm = ctx.packageManager
            if (pkg == ctx.packageName || pm.getPackagesForUid(Binder.getCallingUid())?.contains(pkg) != true) return null
            val signers = pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo?.apkContentsSigners ?: return null
            if (signers.size != 1) return null
            Nip55.Caller(pkg, MessageDigest.getInstance("SHA-256").digest(signers[0].toByteArray()).hex())
        } catch (e: Exception) { null }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? {
        val ctx = context ?: return null
        Store.init(ctx)
        if (!Signer.on || !Store.isPaired) return null
        Signer.asked()
        val type = uri.authority?.substringAfterLast('.')?.lowercase() ?: return null
        val who = caller() ?: return null
        val app = Signer.apps().firstOrNull { it.pkg == who.pkg && it.cert == who.cert } ?: return null
        val args = (selectionArgs ?: projection)?.toList() ?: return null
        val payload = args.getOrNull(0) ?: return null
        val other = args.getOrNull(1) ?: ""
        val user = args.getOrNull(2)?.takeIf { it.isNotBlank() }
        // Another account than the KEY's is never answered here; the sheet says why.
        if (user != null && !Nip55.isOwner(user, app.owner)) return null
        return try {
            when (type) {
                Nip55.GET_PUBLIC_KEY -> row(app.owner)
                Nip55.SIGN_EVENT -> sign(app, payload)
                "nip04_encrypt", "nip04_decrypt", "nip44_encrypt", "nip44_decrypt" -> crypt(app, type, other, payload)
                // Private zaps are not built: refused, so the app does not open a page for each.
                "decrypt_zap_event" -> rejected()
                else -> null
            }
        } catch (e: Exception) { null }
    }

    /** A signature. The KEY signs one at a time, so requests wait their turn (what a person did first), and
     *  the 5 s the KEY is given are counted from this request's own turn, not from the call: twenty relays
     *  asking at once are each signed in turn, none times out by waiting (the review of run 140).
     *   - what an app signs by itself (relay sign-ins) is never answered null: signed, or `rejected`. More
     *     than ten of those waiting, the rest are `rejected` at once; the relay asks again later.
     *   - what a person did, when the KEY has had it 5 s without answering: the KEY is asking on its screen.
     *     null, so the app opens the sheet, which joins the same request and says "check your KEY".
     *   - the KEY away: what an app signs by itself is `rejected`; what a person did goes to the sheet,
     *     which says why. */
    private fun sign(app: io.favillakey.protocol.SignerApp, payload: String): Cursor? {
        val ctx = context ?: return null
        val v = Nip55.decide(Nip55.Request(Nip55.SIGN_EVENT, payload, null, null, null), Nip55.Caller(app.pkg, app.cert), listOf(app), on = true) as? Nip55.Verdict.Sign ?: return null
        val quiet = Nip55.asksByItself(v.event.kind)
        if (Signer.away) return if (quiet) rejected() else null
        val job = Signer.signJob(ctx, app, v.event, quiet) ?: return rejected()
        return when (val a = runBlocking { Signer.turns.answer(job) }) {
            is SignTurns.Answer.Asking -> null
            is SignTurns.Answer.Refuse -> rejected()
            is SignTurns.Answer.Done -> {
                val ev = a.result.getOrNull()
                if (ev != null) row(ev.sig ?: "", ev.json)
                // Away: as above. Declined on the KEY, or dropped: refused, so the same request does not come round again as a page.
                else if (a.result.exceptionOrNull() is KeyAway && !job.quiet) null else rejected()
            }
        }
    }

    /** Encrypt or decrypt. Never a page: an app asks for these all the time, by itself. Answered within
     *  8 s or refused; the KEY's own read gate and limits decide, and nothing of the text is kept. */
    private fun crypt(app: io.favillakey.protocol.SignerApp, type: String, other: String, payload: String): Cursor {
        val ctx = context ?: return rejected()
        if (Signer.away || !Regex("^[0-9a-fA-F]{64}$").matches(other)) return rejected()
        val text = runBlocking { withTimeoutOrNull(8000) { runCatching { Signer.crypt(ctx, app, type, other.lowercase(), payload) }.getOrNull() } }
        return if (text != null) row(text) else rejected()
    }

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
