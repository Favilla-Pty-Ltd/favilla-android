// Signer.kt - signing for other Nostr apps on this phone (NIP-55; firmware
// issues #181 and #182). Android only. The bytes and the rules are in
// protocol/.../SignerApps.kt; this file is what needs Android: who is asking
// (as Android says), the list of allowed apps (sealed at rest), turning the
// way in on and off, and the two jobs with the KEY (let a new app in, sign).
//
// A TEST: on only in debug builds and in a branch's test build (Parked), off
// by default, never run against a KEY when written (30 Dec 2026).
//
// Nothing of a request is logged or kept: the log gets the app's package, the
// kind and how it ended, never content.
package io.favillakey.app

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import io.favillakey.protocol.AppChannel
import io.favillakey.protocol.Bunker
import io.favillakey.protocol.KeyChannel
import io.favillakey.protocol.KeyFailure
import io.favillakey.protocol.LinkEvent
import io.favillakey.protocol.Nip46Client
import io.favillakey.protocol.Nip55
import io.favillakey.protocol.SchnorrEC
import io.favillakey.protocol.SignerApp
import io.favillakey.protocol.SignerMint
import io.favillakey.protocol.hex
import io.favillakey.protocol.unhex
import java.security.MessageDigest
import java.security.SecureRandom

object Signer {
    private val rng = SecureRandom()
    private fun random(n: Int) = ByteArray(n).also { rng.nextBytes(it) }
    const val NOT_NOSTR = "Unlock your KEY and open NOSTR, over Bluetooth. Then try again."

    /** The activity other apps reach with "nostrsigner:". Disabled in the manifest: Favilla is not offered
     *  as a signer to any app until the owner turns this on, and never in a build that parks the feature. */
    private fun component(ctx: Context) = ComponentName(ctx, "io.favillakey.app.NostrSignActivity")

    val on: Boolean get() = Parked.SIGN_FOR_OTHER_APPS && Store.signOn

    fun setOn(ctx: Context, v: Boolean) {
        val want = v && Parked.SIGN_FOR_OTHER_APPS
        Store.signOn = want
        try {
            ctx.packageManager.setComponentEnabledSetting(component(ctx),
                if (want) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
        } catch (e: Exception) { KeyClient.log("signer: could not switch the way in: ${e.javaClass.simpleName}") }
    }

    /** At start: the way in always matches the switch (a public build installed over a test build closes it). */
    fun settle(ctx: Context) {
        val enabled = try { ctx.packageManager.getComponentEnabledSetting(component(ctx)) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED } catch (e: Exception) { false }
        if (enabled != on) setOn(ctx, on)
    }

    fun apps(): List<SignerApp> = SignerApp.list(Store.signerApps)
    private fun keep(list: List<SignerApp>) { Store.signerApps = SignerApp.listJson(list) }

    /** Who started the sheet, as Android says: the package it names and that package's signing certificate.
     *  Null when Android names nobody (started without a result) or the app has more than one signer. */
    fun caller(a: Activity): Nip55.Caller? {
        val pkg = a.callingPackage ?: return null
        if (pkg == a.packageName) return null
        return try {
            val info = a.packageManager.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo ?: return null
            val signers = info.apkContentsSigners ?: return null
            if (signers.size != 1) return null
            Nip55.Caller(pkg, MessageDigest.getInstance("SHA-256").digest(signers[0].toByteArray()).hex())
        } catch (e: Exception) { null }
    }

    fun nameOf(ctx: Context, pkg: String): String = try {
        ctx.packageManager.getApplicationInfo(pkg, 0).loadLabel(ctx.packageManager).toString().take(40)
    } catch (e: Exception) { pkg }

    fun iconOf(ctx: Context, pkg: String): Drawable? = try { ctx.packageManager.getApplicationIcon(pkg) } catch (e: Exception) { null }

    private fun call(ch: KeyChannel): suspend (Int, ByteArray) -> AppChannel.Answer = { cmd, body -> ch.request(cmd, body, timeoutMs = 8000) }

    private fun newSecret(): ByteArray { while (true) { val s = random(32); if (SchnorrEC.xonly(s) != null) return s } }

    private suspend fun ask(ch: KeyChannel, secret: ByteArray, bunkerKey: String, method: String, params: List<String>, seconds: Int, onWaiting: () -> Unit = {}): Nip46Client.Reply {
        val id = random(8).hex()
        val ev = Nip46Client.request(secret, bunkerKey, id, method, params, (System.currentTimeMillis() / 1000).toInt(), random(32), random(32))
            ?: throw KeyFailure("The request couldn't be made.")
        return Nip46Client.call(call(ch), ev, id, { Nip46Client.open(it, secret, bunkerKey) }, System.currentTimeMillis() + seconds * 1000L,
            onWaiting = onWaiting, stray = { BunkerService.stray(it) })
    }

    /** Let a new app in: the KEY asks (ENTER), gives the link once, and the app's own client key connects
     *  with it, all in this one session (the KEY wipes the link when the phone disconnects). Then the
     *  KEY's pubkey is read through that client, which also proves the pairing works. */
    suspend fun allow(ch: KeyChannel, hello: AppChannel.Hello, ctx: Context, who: Nip55.Caller, onLine: (String) -> Unit): SignerApp {
        if (!hello.isNostr) throw KeyFailure(NOT_NOSTR)
        val name = nameOf(ctx, who.pkg)
        onLine("Asking your KEY")
        val link = SignerMint.mint(call(ch), SignerMint.label(name, who.pkg), { shown -> onLine(if (shown) "Press ENTER on your KEY to allow it" else "Go back to the KEY's home page") })
        onLine("Allowed on your KEY. Finishing")
        val secret = newSecret()
        val pub = SchnorrEC.xonly(secret)!!
        try {
            val c = ask(ch, secret, link.bunkerKey, "connect", listOf(link.bunkerKey, link.secret), 20)
            if (c.result != "ack" && c.result != link.secret) throw KeyFailure("Your KEY did not let the app in" + (c.error?.let { ": ${it.take(80)}" } ?: "."))
            val g = ask(ch, secret, link.bunkerKey, "get_public_key", emptyList(), 20)
            val owner = g.result?.lowercase()?.takeIf { Regex("^[0-9a-f]{64}$").matches(it) } ?: throw KeyFailure("Your KEY did not give its public key" + (g.error?.let { ": ${it.take(80)}" } ?: "."))
            val app = SignerApp(who.pkg, who.cert, name, secret.hex(), link.bunkerKey, owner, System.currentTimeMillis() / 1000)
            // A record for the same package (an older certificate, or a pairing made again) gives way, on the KEY too.
            val old = apps().filter { it.pkg == who.pkg }
            keep(apps().filter { it.pkg != who.pkg } + app)
            for (o in old) try { SignerMint.revoke(call(ch), o.clientPub.unhex()) } catch (e: Exception) { }
            KeyClient.log("signer: ${who.pkg} allowed")
            return app
        } catch (e: Exception) {
            // The KEY may have let the client in before this failed: take it out again, so no row is left
            // on the KEY that the phone knows nothing of.
            try { SignerMint.revoke(call(ch), pub) } catch (x: Exception) { }
            KeyClient.log("signer: ${who.pkg} not added (${(e as? KeyFailure)?.text ?: e.javaClass.simpleName})")
            throw e
        }
    }

    /** sign_event: the KEY signs by its own rules (it may ask on its screen); what comes back is handed
     *  over only if it is the owner's signature over exactly what was asked. */
    suspend fun sign(ch: KeyChannel, hello: AppChannel.Hello, app: SignerApp, event: Nip46Client.Unsigned, onWaiting: () -> Unit): LinkEvent {
        if (!hello.isNostr) throw KeyFailure(NOT_NOSTR)
        val r = ask(ch, app.clientSecret.unhex(), app.bunkerKey, Nip55.SIGN_EVENT, listOf(event.json(app.owner)), 75, onWaiting)
        val result = r.result ?: throw KeyFailure(if (r.error.isNullOrBlank()) "Not signed: declined on your KEY, or nobody pressed in time." else "Not signed. Your KEY said: ${r.error!!.take(80)}")
        val signed = Nip46Client.signed(event, result, app.owner)
        if (signed == null) { KeyClient.log("signer: ${app.pkg} kind ${event.kind}: the answer did not match what was asked, not handed over"); throw KeyFailure("The KEY's answer was not a signature over what the app asked for. Nothing was handed to the app.") }
        KeyClient.log("signer: ${app.pkg} kind ${event.kind} signed")
        return signed
    }

    /** Remove an app: the phone forgets its client key at once (so it is refused from now), then the KEY
     *  is asked to drop its row. Returns a line for the page. */
    suspend fun remove(ctx: Context, app: SignerApp): String {
        keep(apps().filter { !(it.pkg == app.pkg && it.cert == app.cert) })
        KeyClient.log("signer: ${app.pkg} removed on the phone")
        return try {
            val gone = KeyClient.session(ctx) { ch, _ -> SignerMint.revoke(call(ch), app.clientPub.unhex()) }
            if (gone) "Removed, on the phone and on your KEY." else "Removed. Your KEY had no row for it."
        } catch (e: Exception) {
            "Removed on this phone, so it is refused from now. Your KEY still lists it: remove it there too (NOSTR > Apps). (" + ((e as? KeyFailure)?.text ?: "the KEY wasn't reached") + ")"
        }
    }
}
