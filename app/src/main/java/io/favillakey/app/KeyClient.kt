// KeyClient.kt - what the screens and the sign-in sheet call: one session with
// the KEY at a time (connect, TIME, HELLO, the work, close), and the pairing run.
package io.favillakey.app

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.content.Context
import io.favillakey.protocol.AppChannel
import io.favillakey.protocol.KeyChannel
import io.favillakey.protocol.KeyFailure
import io.favillakey.protocol.KeyPairing
import io.favillakey.protocol.KeyRefused
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** This phone holds no pairing, or the KEY says it no longer knows this phone. */
class NotPaired(text: String) : KeyFailure(text)

/** PW_RESULT said failed, with the KEY's reason. */
class PwFailed(val reason: Int) : KeyFailure(AppChannel.pwFailedText(reason))

object KeyClient {
    const val NEVER_PAIRED = "This phone isn't paired with your KEY yet. Open the Favilla app and pair it."
    /** One link to the KEY at a time, for the whole app (the Nostr client's link takes it per call). */
    internal val one = Mutex()

    /** The app's Bluetooth log: the last lines, for the Diagnostics card and for bench reports. No secrets are ever logged. */
    val logLines = ArrayDeque<String>()
    fun log(s: String) { synchronized(logLines) { logLines.addLast(s); while (logLines.size > 200) logLines.removeFirst() } }

    /** One session: `work` gets the open channel and the KEY's HELLO. */
    suspend fun <T> session(ctx: Context, work: suspend (KeyChannel, AppChannel.Hello) -> T): T = withContext(Dispatchers.IO) {
        Store.init(ctx)
        // A pairing run has the KEY to itself.
        if (Store.pairingActive) throw KeyFailure("The app is pairing with your KEY. Try again when it has finished.")
        val creds = Store.credentials() ?: throw NotPaired(NEVER_PAIRED)
        val address = Store.trustedAddress ?: throw NotPaired(NEVER_PAIRED)
        one.withLock {
            NostrLink.dropLocked()       // the Nostr client's link steps aside; it comes back with its next call
            val link = BleLink(ctx.applicationContext, ::log)
            try {
                link.open(BleLink.trustedDevice(ctx, address), bond = false)
                val ch = KeyChannel(link, creds, Store)
                ch.log = ::log
                link.onNotify = ch::onNotify
                link.onClosed = { ch.linkClosed("The KEY dropped the link.") }
                val hello = try {
                    ch.start()
                    ch.hello()
                } catch (e: KeyRefused) {
                    // The KEY at the trusted address, on this phone's own bonded link, has no
                    // key for this app (0x08) or no record of this phone (0x0A). Nothing is
                    // cleared without the owner's tap: the pairing page offers both.
                    throw NotPaired(AppChannel.statusText(e.status))
                }
                Store.lastLife = hello.life
                if (Store.pairIdChanged(hello.pairId)) log("the KEY's pair id changed since this phone was paired")
                work(ch, hello)
            } finally {
                link.close()
            }
        }
    }

    /** A job the KEY asks the owner about (PW_SAVE, PW_DELETE, DUP_TIDY...): the
     *  status at once, then PW_RESULT about once a second until it is answered. */
    suspend fun onKey(ch: KeyChannel, cmd: Int, body: ByteArray, ack: (Int) -> String, onAsking: () -> Unit): AppChannel.PwResult {
        val st = ch.ask(cmd, body)
        if (st != 0x00) throw KeyFailure(ack(st))
        onAsking()
        repeat(100) {
            delay(900)
            val r = ch.pwResult()
            when (r.state) {
                0 -> { }
                1 -> return r
                2 -> throw KeyFailure("Declined on the KEY. Nothing was changed.")
                3 -> throw KeyFailure("Nobody answered on the KEY in time. Nothing was changed.")
                4 -> throw KeyFailure("The entry changed on the KEY meanwhile. Read the list again.")
                5 -> throw PwFailed(r.reason)
                else -> throw KeyFailure("The KEY has no job waiting any more.")
            }
        }
        throw KeyFailure("Nobody answered on the KEY in time.")
    }

    /** PAIR THE APP with the KEY the owner tapped. `onStep` is a line for the page; `onCode` the six digits to compare. */
    @SuppressLint("MissingPermission")
    suspend fun pair(ctx: Context, device: BluetoothDevice, onStep: (String) -> Unit, onCode: (String) -> Unit) = withContext(Dispatchers.IO) {
        Store.init(ctx)
        one.withLock {
            NostrLink.dropLocked()
            Store.pairingUntil = System.currentTimeMillis() + 240_000    // at most this long, so a run that died cannot block the app
            val link = BleLink(ctx.applicationContext, ::log)
            try {
                onStep("Connecting to your KEY")
                link.open(device, bond = true, timeoutMs = 15_000)
                onStep("Asking the KEY to pair with this app")
                val p = KeyPairing(link)
                link.onNotify = p::onNotify
                link.onClosed = { p.linkClosed() }
                val creds = p.run(onCode)
                // The KEY's answer passed the MAC made from the key agreed just now: this is the owner's KEY.
                if (!Store.save(creds)) throw KeyFailure("The phone couldn't store the pairing. Try again.")
                Store.trustedAddress = device.address
                onStep("Paired. Checking the channel")
                val ch = KeyChannel(link, creds, Store)
                link.onNotify = ch::onNotify
                link.onClosed = { ch.linkClosed() }
                try {
                    ch.start()
                    val h = ch.hello()
                    Store.lastLife = h.life
                    Store.pairIdChanged(h.pairId)
                } catch (e: KeyFailure) {
                    log("after pairing: ${e.text}")      // the pairing itself is made; the next session will say more
                }
            } finally {
                Store.pairingUntil = 0
                link.close()
            }
        }
    }
}
