// VaultCourier.kt - the pure byte and relay-frame helpers for the vault's
// backup and restore through the phone over Bluetooth (KEY 11q, firmware issue
// #14). The twin of the iPhone app's Vault enum in App/VaultCourier.swift. The
// WebSocket to the relay and the run loop live in the app module (VaultBackup);
// everything here is testable without a phone.
//
// Bytes (docs/BLE_PASSKEY_PROTOCOL.md, "The vault through the phone"):
//   0x3F VAULT_INFO  -> 0xBC [status][vault pub 32][last backup u32][records u16][dirty 1][asked 1][host]
//   0x40 VAULT_GET   [offset u32] -> 0xBD [status][total u32][offset u32][bytes]
//   0x41 VAULT_DONE  [ok][relay message] -> 0xB1 [status]
//   0x42 VAULT_PUT   [total u32][offset u32][bytes] -> 0xBE [state][result][added u16][removed u16]
// The phone sees ciphertext only and can't alter a record.
//
// Firmware issue #131 (19 Dec 2026, KEY 11ih with G0 v31): backup and restore
// are in VAULT mode and only there. The four commands answer on a VAULT session
// (HELLO life 2, the VAULT PIN in); in NOSTR mode, and in VAULT mode on older
// firmware, they answer 0xBF 0x04. The bytes are unchanged. The relay's event
// goes to the KEY exactly as the relay sent it (objectText): the KEY reads it
// with a strict scanner, so it must never be decoded and encoded again.
package io.favillakey.protocol

object VaultCourier {
    const val PUT_CHUNK = 32_000

    /** Issue #131's words. */
    const val VAULT_MODE_LINE = "Backup is in VAULT mode. Restart the KEY and choose VAULT."
    const val PIN_LINE = "Enter the VAULT PIN on the KEY."
    const val OLDER_FIRMWARE = "This needs newer KEY firmware."

    /** HELLO's life decides before anything is asked: 1 is VAULT with the PIN
     *  not in, 3 and 4 are not VAULT. null: go on. */
    fun gate(life: Int): String? = when (life) {
        1 -> PIN_LINE
        3, 4 -> VAULT_MODE_LINE
        else -> null
    }

    /** A refusal's words on a session whose HELLO said VAULT with the PIN in:
     *  0xBF 0x04 there is a KEY before 11ih, not the wrong mode. */
    fun said(why: String, life: Int): String = if (why == VAULT_MODE_LINE && life == 2) OLDER_FIRMWARE else why

    /** The words for 0xBF [status] to one of the four commands; "busy" for 0x06. */
    fun refusal(status: Int): String = when (status) {
        0x04 -> VAULT_MODE_LINE
        0x05 -> PIN_LINE
        0x06 -> "busy"
        else -> AppChannel.statusText(status)
    }

    /** The nudge's vault asks (0xBB: [seq u32][replies waiting 1][vault asks 1]...):
     *  bit0 back up, bit1 restore. 0 when the nudge carries none. */
    fun nudgeAsk(body: ByteArray): Int = if (body.size >= 6) body.u8(5) and 3 else 0

    fun relayUrl(host: String): String? =
        if (host.isNotEmpty() && host.matches(Regex("^[A-Za-z0-9.-]+(:[0-9]{1,5})?$"))) "wss://$host" else null

    /** The KEY's VBR_* result codes, in words a person can act on. */
    fun words(code: Int): String = when (code) {
        0 -> "Done."
        1 -> "This KEY was set up before vault backups existed. Set it up again to get backup keys."
        2 -> VAULT_MODE_LINE
        3 -> "The KEY's signer chip needs its v31 firmware."
        4 -> "The KEY is locked. Enter the VAULT PIN on the KEY."
        5 -> "The KEY has no link to the phone."
        6 -> "The KEY's clock isn't set. Keep the app connected a moment and try again."
        7 -> "The KEY couldn't export the vault."
        8 -> "The KEY's signer chip refused to sign the backup."
        9 -> "The relay couldn't be reached."
        10 -> "The relay refused the backup."
        11 -> "No backup found on the relay."
        12 -> "The relay's copy failed its checks and was not used."
        13 -> "The backup on the relay belongs to a different set of words. Nothing was changed."
        14 -> "The backup needs the vault passphrase. Enter it on the KEY, then try again."
        15 -> "Merging the backup failed."
        16 -> "The KEY ran out of memory."
        17 -> "A restore from the words is pending on the KEY. Restore first."
        18 -> "The relay's copy holds entries this KEY can't keep."
        19 -> "That backup is older than this KEY's last one. Nothing was imported."
        20 -> "Too much for one backup. Everything is still on the KEY."
        else -> "The KEY answered code $code."
    }

    /** The REQ for the newest kind-30078 "favilla-vault" event by the vault key. */
    fun reqFilter(pubkeyHex: String): String =
        """["REQ","v",{"kinds":[30078],"authors":["${pubkeyHex.lowercase()}"],"#d":["favilla-vault"],"limit":1}]"""

    /** The {...} of the event inside a ["EVENT","sub",{...}] frame, verbatim, so
     *  re-encoding never changes a byte the KEY will verify. */
    fun objectText(frame: String): String? {
        val start = frame.indexOf('{'); val end = frame.lastIndexOf('}')
        return if (start in 0 until end) frame.substring(start, end + 1) else null
    }

    // ---- VAULT_PUT / VAULT_GET bodies and answers

    fun putBody(total: Int, offset: Int, chunk: ByteArray): ByteArray =
        le32(total.toLong()) + le32(offset.toLong()) + chunk

    fun getBody(offset: Int): ByteArray = le32(offset.toLong())

    /** 0xBE answer: [state][result][added u16][removed u16]. state 1 done, 2 working. */
    class PutState(val state: Int, val result: Int, val added: Int, val removed: Int)
    fun parsePut(body: ByteArray): PutState? {
        if (body.size < 6) return null
        return PutState(body.u8(0), body.u8(1), body.u8(2) or (body.u8(3) shl 8), body.u8(4) or (body.u8(5) shl 8))
    }

    /** 0xBD answer: [status][total u32][offset u32][bytes]. status 0 = ok. */
    class GetChunk(val status: Int, val total: Int, val offset: Int, val data: ByteArray)
    fun parseGet(body: ByteArray): GetChunk? {
        if (body.size < 9) return null
        val r = Reader(body, 1)
        val total = r.u32le().toInt(); val offset = r.u32le().toInt()
        return GetChunk(body.u8(0), total, offset, body.copyOfRange(9, body.size))
    }

    /** VAULT_DONE body: [ok] then the relay/app message. ok 1 taken, 0 refused, 2 not reached. */
    fun doneBody(ok: Int, message: String = ""): ByteArray =
        byteArrayOf(ok.toByte()) + message.take(200).toByteArray(Charsets.UTF_8)
}
