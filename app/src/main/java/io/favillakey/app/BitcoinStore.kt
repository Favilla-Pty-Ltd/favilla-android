// BitcoinStore.kt - the wallets BITCOIN mode holds and what it knows about them.
// A wallet here is watch-only: a descriptor (public keys, or numbered addresses,
// or a vault's public lock) and the transactions read from a server. No private
// key is ever on the phone; the KEY signs, by QR, in its BITCOIN door with its
// radios off. Twin of favilla-ios App/Bitcoin/BitcoinStore.swift.
//
// First slice (14 Dec 2026): the wallets, the demo data and the derived view.
// The Electrum client, live updates, sync, the vault spend pages and the QR
// flows are :app work still to come; the engine for all of it is in :protocol.
package io.favillakey.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.favillakey.protocol.AddressSet
import io.favillakey.protocol.BitcoinTx
import io.favillakey.protocol.Descriptor
import io.favillakey.protocol.TxIn
import io.favillakey.protocol.TxOut
import io.favillakey.protocol.WalletData
import io.favillakey.protocol.WalletView

class BitcoinWallet(
    val id: String,
    var name: String,
    var descriptor: String,                // with its checksum
    var data: WalletData = WalletData(),
    var registered: Boolean = false,       // multisig: the owner said the KEY has registered it
    var vaultRequest: ByteArray? = null,
    var vaultTx: ByteArray? = null,
) {
    val parsed: Descriptor? get() = Descriptor.parse(descriptor)
}

object BitcoinStore {
    val wallets = mutableStateListOf<BitcoinWallet>()
    /** The wallet the owner has opened, or null on the BITCOIN home page. */
    var open by mutableStateOf<BitcoinWallet?>(null)
    var adding by mutableStateOf(false)
    /** The owner's currency for showing amounts ("AUD", "USD"...), or "" for none (then no price is ever fetched). */
    var currency by mutableStateOf("")
    /** One bitcoin in that currency; set by the price fetch (not wired yet). */
    var price: Double? = null

    val currencies = listOf("AUD", "USD", "EUR", "GBP", "CAD", "CHF", "JPY")

    private val viewCache = HashMap<String, Pair<WalletData, WalletView>>()
    private val viewOf = HashMap<String, String>()

    /** The wallet as the screens read it, worked out from its descriptor and stored transactions; cached. */
    fun view(w: BitcoinWallet): WalletView? {
        val cached = viewCache[w.id]
        if (cached != null && cached.first == w.data && viewOf[w.id] == w.descriptor) return cached.second
        val d = w.parsed ?: return null
        val v = WalletView(d, w.data)
        viewCache[w.id] = w.data to v
        viewOf[w.id] = w.descriptor
        return v
    }

    /** "A$1,234.56" for an amount of sats, or null with no currency or price yet. */
    fun fiat(sats: Long): String? {
        val p = price ?: return null
        if (currency.isEmpty()) return null
        val value = sats.toDouble() / 100_000_000 * p
        val symbol = when (currency) { "AUD", "USD", "CAD" -> "$"; "EUR" -> "€"; "GBP" -> "£"; "JPY" -> "¥"; else -> "" }
        return if (currency == "JPY") "$symbol${"%,.0f".format(value)} $currency" else "$symbol${"%,.2f".format(value)} $currency"
    }

    private var loadedDemo: String? = null

    fun reset() { wallets.clear(); open = null; adding = false; currency = ""; price = null; viewCache.clear(); viewOf.clear(); loadedDemo = null }

    /** Sample wallets for the screenshots (public BIP-39 test vectors: never fund these). Mirrors iOS BitcoinDemo. */
    fun loadDemo(mode: String) {
        if (loadedDemo == mode) return
        reset(); loadedDemo = mode
        if (mode == "btc-wallet" || mode == "btc-send-review" || mode == "btc-send-fiat") { currency = "AUD"; price = 152_300.0 }
        val d = Descriptor.parse(single) ?: return
        val data = WalletData().apply { tip = 926_010 }
        fun fund(index: Long, value: Long, height: Int, salt: Byte): ByteArray {
            val t = BitcoinTx()
            t.inputs.add(TxIn(ByteArray(32) { salt }, 0))
            t.outputs.add(TxOut(value, d.scriptPubKey(false, index) ?: ByteArray(0)))
            data.txs[t.txid] = WalletData.StoredTx(t.serialized().hex(), height)
            if (height > 0) data.times[height] = 1_795_300_000 + (height - 925_000) * 600
            return t.txidWire
        }
        fund(0, 1_250_000, 925_100, 1); fund(1, 310_000, 925_640, 2); fund(2, 84_000, 926_004, 3); fund(3, 42_000, 0, 4)
        // Address 5 was paid, spent from, then paid again: that last coin sits behind a public key the chain has seen.
        val first = fund(4, 200_000, 925_200, 5)
        val out = BitcoinTx()
        out.inputs.add(TxIn(first, 0))
        out.outputs.add(TxOut(199_000, byteArrayOf(0x00, 0x14) + ByteArray(20) { 0x5a }))
        data.txs[out.txid] = WalletData.StoredTx(out.serialized().hex(), 925_300)
        data.times[925_300] = 1_795_300_000 + 300 * 600
        fund(4, 95_000, 925_900, 6)
        data.receiveUsed = 5
        data.syncedAt = 1_795_910_000
        wallets.add(BitcoinWallet("demo-single", "Favilla KEY", d.textWithChecksum, data))
        if (mode == "btc-wallet") open = wallets.first()
        if (mode == "btc-add") adding = true
    }

    companion object {
        /** The public BIP-39 test vector wallet (same string as the iPhone app's BitcoinDemo.single). */
        const val single = "wpkh([73c5da0a/84h/0h/0h]xpub6CatWdiZiodmUeTDp8LT5or8nmbKNcuyvz7WyksVFkKB4RHwCD3XyuvPEbvqAQY3rAPshWcMLoP2fMFMKHPJ4ZeZXYVUhLv1VMrjPC7PW6V/<0;1>/*)"
    }
}
