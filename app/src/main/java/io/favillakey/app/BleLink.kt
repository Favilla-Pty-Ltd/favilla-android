// BleLink.kt - the Bluetooth under the app channel: find the KEY by the Favilla
// service, connect, bond when a pairing run asks for it, subscribe to 8F1A0006
// and write whole reports to 8F1A0005.
// Built against favilla-key-firmware docs/BLE_PASSKEY_PROTOCOL.md, "GATT".
// The twin of the Bluetooth half of the iPhone app's Shared/KeySession.swift.
//
// NOT RUN ON A PHONE YET (written 2 Dec 2026 before the test phone arrived):
// every step logs a timed line, so the first bench run shows where it stops.
package io.favillakey.app

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.ParcelUuid
import io.favillakey.protocol.KeyFailure
import io.favillakey.protocol.KeyWire
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import java.util.UUID

@SuppressLint("MissingPermission")   // every entry point checks allowed() first
class BleLink(private val ctx: Context, private val log: (String) -> Unit = {}) : KeyWire {
    companion object {
        private fun fav(n: String) = UUID.fromString("8F1A$n-6B2E-4C8D-9A3E-5F7C2D1E0B4A")
        val SERVICE: UUID = fav("0001")
        val CHAN_IN: UUID = fav("0005")
        val CHAN_OUT: UUID = fav("0006")
        val FIDO_CONTROL: UUID = fav("0010")
        val FIDO_STATUS: UUID = fav("0011")
        val FIDO_LENGTH: UUID = fav("0012")
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        const val NOT_ALLOWED = "Favilla isn't allowed to use Bluetooth. Open the Favilla app and allow Nearby devices."
        const val BLUETOOTH_OFF = "Bluetooth is off on this phone. Turn it on, then try again."
        const val CANT_FIND = "Can't find your KEY. Check it's on, in Bluetooth mode, and near this phone."

        fun allowed(ctx: Context): Boolean =
            ctx.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED &&
                ctx.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED

        fun adapter(ctx: Context): BluetoothAdapter? = ctx.getSystemService(BluetoothManager::class.java)?.adapter

        /** Throws the sentence to show when Bluetooth cannot be used at all. */
        fun ready(ctx: Context): BluetoothAdapter {
            if (!allowed(ctx)) throw KeyFailure(NOT_ALLOWED)
            val a = adapter(ctx) ?: throw KeyFailure("This phone has no Bluetooth.")
            if (!a.isEnabled) throw KeyFailure(BLUETOOTH_OFF)
            return a
        }

        class Found(val device: BluetoothDevice, val name: String, val rssi: Int)

        /** The keyboard service. With its Bluetooth set to "App and keyboard" the KEY advertises this one, not its own. */
        val HID: UUID = UUID.fromString("00001812-0000-1000-8000-00805f9b34fb")

        /**
         * Scan for KEYs: by the Favilla service ("App only", always advertised) or by the keyboard service ("App and
         * keyboard", 15 s after a press and while PAIR A PHONE is open), as the iPhone app does. A keyboard is listed
         * only if its name is a KEY's. Returns the callback to hand to stopScan.
         */
        fun startScan(ctx: Context, log: (String) -> Unit = {}, onFailed: (String) -> Unit = {}, onFound: (Found) -> Unit): ScanCallback {
            val a = ready(ctx)
            val seen = HashSet<String>()
            val cb = object : ScanCallback() {
                override fun onScanResult(callbackType: Int, result: ScanResult) {
                    val named = result.scanRecord?.deviceName ?: result.device.name
                    val own = result.scanRecord?.serviceUuids?.contains(ParcelUuid(SERVICE)) == true
                    if (!own && named?.startsWith("Favilla") != true) return       // someone's keyboard, not a KEY
                    if (seen.add(result.device.address)) log("search: found " + (named ?: "a KEY") + (if (own) "" else " (keyboard service)") + ", " + result.rssi + " dBm")
                    onFound(Found(result.device, named ?: "Favilla KEY", result.rssi))
                }
                override fun onScanFailed(errorCode: Int) {
                    log("search: the phone refused the scan (error $errorCode)")
                    onFailed("This phone would not search for the KEY (Bluetooth scan error $errorCode). Turn the phone's Bluetooth off and on, then try again.")
                }
            }
            val filters = listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid(SERVICE)).build(), ScanFilter.Builder().setServiceUuid(ParcelUuid(HID)).build())
            val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
            a.bluetoothLeScanner?.startScan(filters, settings, cb) ?: throw KeyFailure(BLUETOOTH_OFF)
            log("search: looking for a KEY (its own service, or its keyboard service)")
            return cb
        }

        fun stopScan(ctx: Context, cb: ScanCallback?) {
            if (cb == null || !allowed(ctx)) return
            try { adapter(ctx)?.bluetoothLeScanner?.stopScan(cb) } catch (e: Exception) { }
        }

        /** The KEY at the address this phone trusts. A paired phone never tries a KEY at another address. */
        fun trustedDevice(ctx: Context, address: String): BluetoothDevice {
            val a = ready(ctx)
            a.bondedDevices?.firstOrNull { it.address.equals(address, ignoreCase = true) }?.let { return it }
            return a.getRemoteLeDevice(address, BluetoothDevice.ADDRESS_TYPE_RANDOM)
        }
    }

    private sealed class Ev {
        object Connected : Ev()
        class Disconnected(val status: Int) : Ev()
        class Mtu(val mtu: Int) : Ev()
        class Services(val status: Int) : Ev()
        class Subscribed(val status: Int) : Ev()
        class Bond(val state: Int) : Ev()
    }

    private val events = Channel<Ev>(Channel.UNLIMITED)
    private val written = Channel<Int>(Channel.UNLIMITED)
    private var gatt: BluetoothGatt? = null
    private var chanIn: BluetoothGattCharacteristic? = null
    private var mtu = 23
    private val t0 = System.currentTimeMillis()
    @Volatile private var closed = false
    @Volatile var onNotify: (ByteArray) -> Unit = {}
    @Volatile var onClosed: () -> Unit = {}

    private fun mark(s: String) = log("%5d ms %s".format(System.currentTimeMillis() - t0, s))

    /** Whole 64-byte reports per write: the MTU less 3 bytes of header, at most 8 (the KEY's limit). */
    override val perWrite: Int get() = maxOf(1, minOf(8, (mtu - 3) / 64))

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                events.trySend(Ev.Connected)
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                mark("disconnected, status $status")
                events.trySend(Ev.Disconnected(status))
                written.trySend(-1)
                val was = closed
                closed = true
                chanIn = null
                try { g.close() } catch (e: Exception) { }
                if (!was) onClosed()
            }
        }
        override fun onMtuChanged(g: BluetoothGatt, m: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) mtu = m
            events.trySend(Ev.Mtu(m))
        }
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) { events.trySend(Ev.Services(status)) }
        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            if (d.uuid == CCCD) events.trySend(Ev.Subscribed(status))
        }
        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            if (c.uuid == CHAN_IN) written.trySend(status)
        }
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            if (c.uuid == CHAN_OUT) onNotify(value)
        }
        override fun onServiceChanged(g: BluetoothGatt) { mark("the KEY's services changed") }
    }

    private suspend inline fun <reified T : Ev> await(ms: Long, late: String): T {
        try {
            return withTimeout(ms) {
                var got: T? = null
                while (got == null) {
                    val e = events.receive()
                    if (e is Ev.Disconnected) throw KeyFailure(if (e.status == 0) "The KEY dropped the link." else "The KEY dropped the link (status ${e.status}).")
                    if (e is T) got = e
                }
                got
            }
        } catch (e: TimeoutCancellationException) {
            throw KeyFailure(late)
        }
    }

    /** Connect and open the app channel. `bond`: a pairing run the owner started may
     *  make the phone's Bluetooth pairing; nothing else may (it would put a pairing
     *  prompt up from a background sign-in). */
    suspend fun open(device: BluetoothDevice, bond: Boolean, timeoutMs: Long = 10_000) {
        ready(ctx)
        mark("connecting")
        val g = device.connectGatt(ctx, false, callback, BluetoothDevice.TRANSPORT_LE) ?: throw KeyFailure(CANT_FIND)
        gatt = g
        try {
            await<Ev.Connected>(timeoutMs, CANT_FIND)
            mark("connected")
            // A 64-byte report needs an MTU of 67; ask for the most, the KEY answers with what it takes.
            if (g.requestMtu(517)) {
                try { await<Ev.Mtu>(3000, "") } catch (e: KeyFailure) { if (closed) throw e }
            }
            mark("MTU $mtu")
            if (!g.discoverServices()) throw KeyFailure("Couldn't read the KEY's services.")
            if (await<Ev.Services>(8000, "Couldn't read the KEY's services.").status != BluetoothGatt.GATT_SUCCESS) throw KeyFailure("Couldn't read the KEY's services.")
            val svc = g.getService(SERVICE) ?: throw KeyFailure("No Favilla service on the KEY.")
            val out = svc.getCharacteristic(CHAN_OUT)
            val cin = svc.getCharacteristic(CHAN_IN)
            if (out == null || cin == null) throw KeyFailure("No app channel on the KEY. It needs newer firmware, or the phone has an old copy of its services: forget the KEY in the phone's Bluetooth settings and pair again.")
            if (device.bondState != BluetoothDevice.BOND_BONDED) {
                if (!bond) throw KeyFailure("This phone's Bluetooth pairing with the KEY is gone. Pair again in the Favilla app.")
                bondNow(device)
            }
            g.setCharacteristicNotification(out, true)
            val d = out.getDescriptor(CCCD) ?: throw KeyFailure("The KEY's app channel can't be subscribed to.")
            if (g.writeDescriptor(d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) != BluetoothStatusCodes.SUCCESS) throw KeyFailure("Couldn't subscribe to the KEY.")
            val st = await<Ev.Subscribed>(8000, "Couldn't subscribe to the KEY.").status
            if (st != BluetoothGatt.GATT_SUCCESS) throw KeyFailure("Couldn't subscribe to the KEY (status $st).")
            chanIn = cin
            mark("subscribed")
        } catch (e: Throwable) {
            close()
            throw e
        }
    }

    /** The phone's own Bluetooth pairing (numeric comparison): the phone shows its
     *  prompt, the KEY shows the number. Needs PAIR A PHONE open on the KEY. */
    private suspend fun bondNow(device: BluetoothDevice) {
        mark("asking the phone to pair with the KEY")
        val rx = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                val d: BluetoothDevice? = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                if (d?.address == device.address) events.trySend(Ev.Bond(i.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.BOND_NONE)))
            }
        }
        ctx.registerReceiver(rx, IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED), Context.RECEIVER_EXPORTED)   // a protected system broadcast: only the system can send it
        try {
            if (!device.createBond()) throw KeyFailure("The phone couldn't start Bluetooth pairing with the KEY.")
            while (true) {
                val b = await<Ev.Bond>(60_000, "The phone's Bluetooth pairing wasn't finished in time. Open Pair a phone on the KEY and try again.")
                if (b.state == BluetoothDevice.BOND_BONDED) break
                if (b.state == BluetoothDevice.BOND_NONE) throw KeyFailure("The phone's Bluetooth pairing was refused or cancelled. On the KEY: ${io.favillakey.protocol.KeyMenu.pairAPhone()}, then try again.")
            }
            mark("the phone is paired with the KEY")
            delay(600)       // let the stack settle (it may read the services again) before subscribing
        } finally {
            try { ctx.unregisterReceiver(rx) } catch (e: Exception) { }
        }
    }

    override suspend fun write(value: ByteArray) {
        val g = gatt
        val ch = chanIn
        if (closed || g == null || ch == null) throw KeyFailure("The link to the KEY closed.")
        val type = if (ch.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0)
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE else BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        var tries = 0
        while (true) {
            while (written.tryReceive().isSuccess) { /* drop what an earlier write left */ }
            val rc = g.writeCharacteristic(ch, value, type)
            if (rc == BluetoothStatusCodes.SUCCESS) {
                val st = try { withTimeout(5000) { written.receive() } } catch (e: TimeoutCancellationException) { throw KeyFailure("Write to the KEY timed out.") }
                if (st == BluetoothGatt.GATT_SUCCESS) return
                if (st == -1) throw KeyFailure("The KEY dropped the link.")
                // The link is not encrypted yet (the phone starts that itself for a bonded KEY): wait and send again.
                val auth = st == BluetoothGatt.GATT_INSUFFICIENT_AUTHENTICATION || st == BluetoothGatt.GATT_INSUFFICIENT_ENCRYPTION || st == 137
                if (!auth || ++tries > 4) throw KeyFailure("Write to the KEY failed (status $st).")
                mark("write refused ($st), waiting for the link to be encrypted")
                delay(700)
            } else {
                if (++tries > 40) throw KeyFailure("Write to the KEY failed (code $rc).")
                delay(25)        // the stack is still busy with the write before
            }
        }
    }

    fun close() {
        val was = closed
        closed = true
        chanIn = null
        val g = gatt
        gatt = null
        if (g != null) {
            try { g.disconnect() } catch (e: Exception) { }
            try { g.close() } catch (e: Exception) { }
        }
        if (!was) mark("closed")
    }
}
