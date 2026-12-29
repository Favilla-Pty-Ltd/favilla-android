// ImportFromApp.kt - "From another app": Android's Credential Transfer (firmware issue #177, 30 Dec 2026).
//
// Android shows the password apps on the phone that offer an export, the owner picks one and approves there,
// and the answer is FIDO CXF 1.0 as JSON. Only what the KEY takes is asked for: logins, sign-in codes and
// notes. Passkeys are NOT asked for: CXF carries a passkey's private key, and the KEY makes its own.
//
// Where the JSON goes: the library (androidx.credentials.providerevents, a beta, pinned in build.gradle.kts)
// has the other app write it to a file in this app's own cache folder (cache/import_export_temp), reads it
// into memory and deletes the file. That file is the one moment the hand-over is on disk, in a folder no
// other app can read; `clean` deletes anything left there, after every run and when the app starts. This
// app writes the JSON nowhere and logs none of it.
package io.favillakey.app

import android.app.Activity
import android.content.Context
import androidx.credentials.providerevents.ProviderEventsManager
import androidx.credentials.providerevents.exception.ImportCredentialsCancellationException
import androidx.credentials.providerevents.exception.ImportCredentialsException
import androidx.credentials.providerevents.exception.ImportCredentialsNoExportOptionException
import androidx.credentials.providerevents.exception.ImportCredentialsProviderConfigurationException
import androidx.credentials.providerevents.transfer.ImportCredentialsRequest
import io.favillakey.protocol.KeyMenu
import java.io.File

object ImportFromApp {
    /** FIDO CXF credential types: what the KEY takes, and nothing else. Never "passkey". */
    val TYPES = setOf("basic-auth", "totp", "note")

    sealed class Answer {
        /** The CXF JSON, in memory only. */
        class Got(val json: String) : Answer()
        object Cancelled : Answer()
        class Failed(val why: String) : Answer()
    }

    suspend fun ask(activity: Activity): Answer {
        clean(activity)
        return try {
            val r = ProviderEventsManager.create(activity).importCredentials(activity, ImportCredentialsRequest(TYPES, emptySet()))
            Answer.Got(r.response.responseJson)
        } catch (e: ImportCredentialsCancellationException) {
            Answer.Cancelled
        } catch (e: ImportCredentialsNoExportOptionException) {
            Answer.Failed(KeyMenu.Import.NO_APP)
        } catch (e: ImportCredentialsProviderConfigurationException) {
            Answer.Failed("Google Play services on this phone is missing or too old for this. Use a file instead.")
        } catch (e: ImportCredentialsException) {
            Answer.Failed("The other app handed nothing over. Try again, or use a file instead.")
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // Anything else from a beta library: never the hand-over's text, only the kind of failure.
            Answer.Failed("This phone could not start the hand-over (${e.javaClass.simpleName}). Use a file instead.")
        } finally {
            clean(activity)
        }
    }

    /** Delete whatever the library's transfer left in the cache. */
    fun clean(ctx: Context) {
        try { File(ctx.cacheDir, "import_export_temp").listFiles()?.forEach { it.delete() } } catch (e: Exception) { }
    }
}
