// FavillaCredentialService.kt - Favilla as a credential provider (Credential
// Manager, Android 14 and later): passwords and passkeys for other apps and
// browsers, kept on the KEY. The twin of the iPhone app's AutoFill extension.
//
// This service only says "Favilla can do this": one entry for a password, one
// for a passkey, one for saving. It never talks to the KEY and holds no list of
// accounts. The work happens in SheetActivity once the owner picks Favilla.
//
// NOT RUN ON A PHONE YET (written 2 Dec 2026 before the test phone arrived).
package io.favillakey.app.provider

import android.app.PendingIntent
import android.content.Intent
import android.os.CancellationSignal
import android.os.OutcomeReceiver
import androidx.credentials.exceptions.ClearCredentialException
import androidx.credentials.exceptions.CreateCredentialException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.provider.BeginCreateCredentialRequest
import androidx.credentials.provider.BeginCreateCredentialResponse
import androidx.credentials.provider.BeginCreatePasswordCredentialRequest
import androidx.credentials.provider.BeginCreatePublicKeyCredentialRequest
import androidx.credentials.provider.BeginGetCredentialRequest
import androidx.credentials.provider.BeginGetCredentialResponse
import androidx.credentials.provider.BeginGetPasswordOption
import androidx.credentials.provider.BeginGetPublicKeyCredentialOption
import androidx.credentials.provider.CreateEntry
import androidx.credentials.provider.CredentialProviderService
import androidx.credentials.provider.PasswordCredentialEntry
import androidx.credentials.provider.ProviderClearCredentialStateRequest
import androidx.credentials.provider.PublicKeyCredentialEntry

class FavillaCredentialService : CredentialProviderService() {
    companion object {
        const val GET_PASSWORD = "io.favillakey.app.GET_PASSWORD"
        const val GET_PASSKEY = "io.favillakey.app.GET_PASSKEY"
        const val CREATE = "io.favillakey.app.CREATE"
    }

    private var code = 0

    /** The system adds the request to the intent, so it has to be mutable; it only ever opens this app's own sheet. */
    private fun pending(action: String): PendingIntent = PendingIntent.getActivity(
        this, ++code, Intent(this, SheetActivity::class.java).setAction(action).setPackage(packageName),
        PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    override fun onBeginGetCredentialRequest(
        request: BeginGetCredentialRequest, cancellationSignal: CancellationSignal,
        callback: OutcomeReceiver<BeginGetCredentialResponse, GetCredentialException>,
    ) {
        val b = BeginGetCredentialResponse.Builder()
        for (opt in request.beginGetCredentialOptions) {
            when (opt) {
                is BeginGetPasswordOption -> b.addCredentialEntry(
                    PasswordCredentialEntry.Builder(this, "Password on your KEY", pending(GET_PASSWORD), opt)
                        .setDisplayName("Pick the login on the KEY, press ENTER").build()
                )
                is BeginGetPublicKeyCredentialOption -> b.addCredentialEntry(
                    PublicKeyCredentialEntry.Builder(this, "Passkey on your KEY", pending(GET_PASSKEY), opt)
                        .setDisplayName("Press ENTER on the KEY").build()
                )
                else -> { }
            }
        }
        callback.onResult(b.build())
    }

    override fun onBeginCreateCredentialRequest(
        request: BeginCreateCredentialRequest, cancellationSignal: CancellationSignal,
        callback: OutcomeReceiver<BeginCreateCredentialResponse, CreateCredentialException>,
    ) {
        val b = BeginCreateCredentialResponse.Builder()
        if (request is BeginCreatePublicKeyCredentialRequest || request is BeginCreatePasswordCredentialRequest) {
            b.addCreateEntry(CreateEntry.Builder("Favilla KEY", pending(CREATE)).setDescription("Kept on your Favilla KEY, not on this phone").build())
        }
        callback.onResult(b.build())
    }

    override fun onClearCredentialStateRequest(
        request: ProviderClearCredentialStateRequest, cancellationSignal: CancellationSignal,
        callback: OutcomeReceiver<Void?, ClearCredentialException>,
    ) {
        callback.onResult(null)      // the app keeps no sign-in state to clear
    }
}
