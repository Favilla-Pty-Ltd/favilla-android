// Store.kt - the little the app keeps: the pairing (the channel key and client
// id, sealed by a key in the Android Keystore that never leaves this phone), the
// request counter, which KEY has proved it holds that pairing, and the KEY's
// last mode. No password is ever kept here.
// The twin of Credentials, KeyTrust, PairIdentity and KeyLife in the iPhone app.
package io.favillakey.app

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import io.favillakey.protocol.CounterStore
import io.favillakey.protocol.Credentials
import io.favillakey.protocol.hex
import io.favillakey.protocol.unhex
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

object Store : CounterStore {
    private const val ALIAS = "favilla.channel.wrap"
    private lateinit var prefs: SharedPreferences
    private val lock = Any()

    fun init(ctx: Context) {
        if (!::prefs.isInitialized) prefs = ctx.applicationContext.getSharedPreferences("favilla", Context.MODE_PRIVATE)
    }

    // ---- the pairing

    private fun wrapKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        g.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return g.generateKey()
    }

    fun credentials(): Credentials? {
        val s = prefs.getString("creds", null) ?: return null
        return try {
            val d = Base64.decode(s, Base64.NO_WRAP)
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, wrapKey(), GCMParameterSpec(128, d, 0, 12))
            Credentials.unpack(c.doFinal(d, 12, d.size - 12))
        } catch (e: Exception) {
            null
        }
    }

    val isPaired: Boolean get() = prefs.contains("creds")

    /** Keep a new pairing. Its counter starts afresh: the next request uses 1. */
    fun save(creds: Credentials): Boolean = try {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, wrapKey())
        val sealed = c.iv + c.doFinal(creds.packed())
        synchronized(lock) {
            prefs.edit().putString("creds", Base64.encodeToString(sealed, Base64.NO_WRAP)).putLong("ctr", 0).remove("pairId").putBoolean("clientReset", true).commit()
        }
    } catch (e: Exception) {
        false
    }

    /** Everything the app holds for the KEY goes. Only on the owner's tap, or when the KEY this phone trusts says the pairing is gone. */
    fun forgetPairing() {
        Signer.forgotten()
        synchronized(lock) { prefs.edit().remove("creds").remove("ctr").remove("trusted").remove("pairId").remove("life").remove("signerApps").remove("signInRelays").putBoolean("clientReset", true).commit() }
    }

    // ---- the counter: strictly rising, written before it is used

    override fun next(): Long = synchronized(lock) {
        val n = prefs.getLong("ctr", 0) + 1
        prefs.edit().putLong("ctr", n).commit()
        n
    }

    override fun raiseAbove(floor: Long) {
        synchronized(lock) { if (prefs.getLong("ctr", 0) <= floor) prefs.edit().putLong("ctr", floor).commit() }
    }

    // ---- which KEY is this phone's: only one whose answer has passed the MAC

    var trustedAddress: String?
        get() = prefs.getString("trusted", null)
        set(v) { prefs.edit().putString("trusted", v).apply() }

    // ---- the KEY's pair id (HELLO): when it changes, the KEY was wiped and set up again

    /** Note the pair id a HELLO carried. True when it differs from the one on record. */
    fun pairIdChanged(id: ByteArray?): Boolean {
        if (id == null) return false
        val old = prefs.getString("pairId", null)
        if (old == null) { prefs.edit().putString("pairId", id.hex()).apply(); return false }
        return !old.unhex().contentEquals(id)
    }

    // ---- the KEY's mode, last heard

    var lastLife: Int
        get() = prefs.getInt("life", 0)
        set(v) { prefs.edit().putInt("life", v).apply() }

    // ---- a pairing run has the KEY to itself

    var pairingUntil: Long
        get() = prefs.getLong("pairingUntil", 0)
        set(v) { prefs.edit().putLong("pairingUntil", v).apply() }
    val pairingActive: Boolean get() = pairingUntil > System.currentTimeMillis()

    // ---- the last login Favilla filled, by site family and time only (never the password)

    fun noteFill(family: String) { prefs.edit().putString("lastFill", family).putLong("lastFillAt", System.currentTimeMillis()).apply() }
    fun filledWithin(family: String, ms: Long): Boolean =
        prefs.getString("lastFill", null) == family && System.currentTimeMillis() - prefs.getLong("lastFillAt", 0) < ms

    // ---- the Nostr client: how this phone reaches the KEY for it

    /** "bluetooth" (the KEY's NOSTR Bluetooth mode, over the paired app channel) or "wifi". */
    /** The browsers this phone has paired for the browser link (firmware issue #136): a public key, a name and
     *  a date each. Never a site, a username or a password. */
    var pairedBrowsers: String
        get() = prefs.getString("pairedBrowsers", null) ?: ""
        set(v) { prefs.edit().putString("pairedBrowsers", v).apply() }

    var nostrRoute: String
        // Bluetooth unless the owner chose Wi-Fi (firmware issue #180; before that nothing chosen meant Wi-Fi).
        // A choice the owner made is the stored value, so it is kept across updates. A saved Wi-Fi address
        // is not a choice.
        get() = prefs.getString("nostrRoute", null) ?: "bluetooth"
        set(v) { prefs.edit().putString("nostrRoute", v).apply() }

    /** The KEY's address on the local network, for the Wi-Fi route. */
    var wifiHost: String
        get() = prefs.getString("wifiHost", null) ?: ""
        set(v) { prefs.edit().putString("wifiHost", v.trim()).apply() }

    /** The owner put the "AutoFill is off" row in VAULT away for good (firmware issue #176). */
    var autofillPutAway: Boolean
        get() = prefs.getBoolean("autofillPutAway", false)
        set(v) { prefs.edit().putBoolean("autofillPutAway", v).apply() }

    /** The owner said "Not now" to "Bring your passwords" on an empty vault (firmware issue #177). */
    var importOfferPutAway: Boolean
        get() = prefs.getBoolean("importOfferPutAway", false)
        set(v) { prefs.edit().putBoolean("importOfferPutAway", v).apply() }

    /** Bunker (sign for other apps) on. Off by default. */
    /** How the KEY's relays answered when last asked (BunkerLinkWork): names and times, nothing secret. */
    var relayChecks: String
        get() = prefs.getString("bunkerRelayChecks", "") ?: ""
        set(v) { prefs.edit().putString("bunkerRelayChecks", v).apply() }
    var bunkerOn: Boolean
        get() = prefs.getBoolean("bunkerOn", false)
        set(v) { prefs.edit().putBoolean("bunkerOn", v).apply() }

    /** Sign for apps on this phone (NIP-55, firmware issue #181) on. Off by default. */
    var signOn: Boolean
        get() = prefs.getBoolean("signOn", false)
        set(v) { prefs.edit().putBoolean("signOn", v).commit() }

    /** The apps allowed to ask (package, certificate, name, and each one's own NIP-46 client key), sealed
     *  by the same Keystore key as the pairing. Never an event, a message or anything an app asked for. */
    var signerApps: String
        get() {
            val s = prefs.getString("signerApps", null) ?: return ""
            return try {
                val d = Base64.decode(s, Base64.NO_WRAP)
                val c = Cipher.getInstance("AES/GCM/NoPadding")
                c.init(Cipher.DECRYPT_MODE, wrapKey(), GCMParameterSpec(128, d, 0, 12))
                String(c.doFinal(d, 12, d.size - 12), Charsets.UTF_8)
            } catch (e: Exception) { "" }
        }
        set(v) {
            try {
                val c = Cipher.getInstance("AES/GCM/NoPadding")
                c.init(Cipher.ENCRYPT_MODE, wrapKey())
                val sealed = c.iv + c.doFinal(v.toByteArray(Charsets.UTF_8))
                prefs.edit().putString("signerApps", Base64.encodeToString(sealed, Base64.NO_WRAP)).commit()
            } catch (e: Exception) { }
        }

    /** Apps signed in with "Sign in with Favilla" (firmware issue #183): each one's client key and the relays
     *  its request named, so the relay service listens there too. Never a secret. */
    var signInRelays: String
        get() = prefs.getString("signInRelays", null) ?: ""
        set(v) { prefs.edit().putString("signInRelays", v).apply() }

    /** After an app pairing the client enrols afresh with this KEY: its device pairing is cleared before its next load. */
    var clientReset: Boolean
        get() = prefs.getBoolean("clientReset", false)
        set(v) { prefs.edit().putBoolean("clientReset", v).apply() }
}
