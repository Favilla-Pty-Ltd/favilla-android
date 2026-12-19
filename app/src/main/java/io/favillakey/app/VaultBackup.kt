// VaultBackup.kt - the vault's backup and restore through the phone over
// Bluetooth (KEY 11q, firmware issue #14). The Android twin of the iPhone app's
// Vault enum (App/VaultCourier.swift). Since firmware issue #131 (19 Dec 2026)
// this runs on a VAULT session only (HELLO life 2, the VAULT PIN in). The KEY
// has no internet for this, so this phone is the courier: it fetches the relay's copy and hands
// it to the KEY (VAULT_PUT), the KEY checks, merges, exports and signs, the
// phone collects the signed frame (VAULT_GET) and publishes it to the relay,
// and tells the KEY what the relay said (VAULT_DONE). The phone sees ciphertext
// only and can't alter a record.
package io.favillakey.app

import io.favillakey.protocol.AppChannel
import io.favillakey.protocol.KeyChannel
import io.favillakey.protocol.KeyFailure
import io.favillakey.protocol.VaultCourier
import io.favillakey.protocol.hex
import io.favillakey.protocol.u8
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** What a run ended as. */
sealed class VaultOutcome {
    data class BackedUp(val records: Int, val lastBackup: Long) : VaultOutcome()
    data class Restored(val added: Int, val removed: Int, val result: Int) : VaultOutcome()
    data class Failed(val why: String) : VaultOutcome()
}

object VaultRelay {
    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .pingInterval(0, TimeUnit.SECONDS)
        .build()

    /** The newest kind-30078 favilla-vault event object, verbatim, or null. */
    suspend fun fetchBackup(wss: String, pubkeyHex: String, timeoutMs: Long = 10_000): String? = withContext(Dispatchers.IO) {
        val inbox = Channel<String?>(Channel.UNLIMITED)
        val ws = client.newWebSocket(Request.Builder().url(wss).build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { webSocket.send(VaultCourier.reqFilter(pubkeyHex)) }
            override fun onMessage(webSocket: WebSocket, text: String) { inbox.trySend(text) }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { inbox.trySend(null) }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { inbox.trySend(null) }
        })
        try {
            var best = -1L; var bestObj: String? = null; var ended = false
            withTimeoutOrNull(timeoutMs) {
                while (true) {
                    val s = inbox.receive() ?: break
                    val j = try { JSONArray(s) } catch (e: Exception) { continue }
                    when (j.optString(0)) {
                        "EOSE" -> { ended = true; break }
                        "CLOSED", "NOTICE" -> throw KeyFailure("The vault relay refused the request: " + j.optString(j.length() - 1))
                        "EVENT" -> {
                            val ev = j.optJSONObject(2) ?: continue
                            if (ev.optInt("kind") != 30078) continue
                            if (!ev.optString("pubkey").equals(pubkeyHex, true)) continue
                            val at = ev.optLong("created_at", -1)
                            val obj = VaultCourier.objectText(s)
                            // The KEY gets the text exactly as the relay sent it (issue #131: it
                            // reads it with a strict scanner); the parsed copy is only looked at.
                            if (obj != null && at >= best) { best = at; bestObj = obj }
                        }
                    }
                }
            }
            // No EOSE and no event: the relay never answered. That is not "no backup there":
            // the KEY would then publish over a copy it had not merged.
            if (!ended && bestObj == null) throw KeyFailure("The vault relay couldn't be reached.")
            bestObj
        } finally {
            ws.cancel()
        }
    }

    /** Publish the KEY's signed frame as is; the relay's OK (accepted, message). */
    suspend fun publish(wss: String, frame: String, timeoutMs: Long = 10_000): Pair<Boolean, String>? = withContext(Dispatchers.IO) {
        val inbox = Channel<String?>(Channel.UNLIMITED)
        val id = try { JSONArray(frame).optJSONObject(1)?.optString("id") } catch (e: Exception) { null }
        val ws = client.newWebSocket(Request.Builder().url(wss).build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { webSocket.send(frame) }
            override fun onMessage(webSocket: WebSocket, text: String) { inbox.trySend(text) }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { inbox.trySend(null) }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { inbox.trySend(null) }
        })
        try {
            withTimeoutOrNull(timeoutMs) {
                while (true) {
                    val s = inbox.receive() ?: return@withTimeoutOrNull null
                    val j = try { JSONArray(s) } catch (e: Exception) { continue }
                    if (j.length() < 3 || j.optString(0) != "OK") continue
                    if (id != null && j.optString(1) != id) continue
                    return@withTimeoutOrNull (j.optBoolean(2) to (if (j.length() > 3) j.optString(3) else ""))
                }
                @Suppress("UNREACHABLE_CODE") null
            }
        } finally {
            ws.cancel()
        }
    }
}

object VaultRun {
    private fun refusal(a: AppChannel.Answer): String? {
        if (a.rsp != AppChannel.R_ERR) return null
        return VaultCourier.refusal(a.body.firstOrNull()?.toInt()?.and(0xFF) ?: 0xFF)
    }

    /** VAULT_INFO: it changes nothing on the KEY. */
    suspend fun info(ch: KeyChannel): AppChannel.VaultInfo {
        val a = ch.request(AppChannel.C_VAULT_INFO, ByteArray(0), timeoutMs = 6000)
        refusal(a)?.let { throw KeyFailure(it) }
        val i = if (a.rsp == AppChannel.R_VAULT_INFO) AppChannel.parseVaultInfo(a.body) else null
        return i ?: throw KeyFailure(VaultCourier.OLDER_FIRMWARE)
    }

    /** Steps 1 and 2: the relay's copy into the KEY. The KEY's verdict. */
    private suspend fun restore(ch: KeyChannel, i: AppChannel.VaultInfo, log: (String) -> Unit, step: (String) -> Unit): Triple<Int, Int, Int> {
        if (i.status != 0 && i.status != 11) throw KeyFailure(VaultCourier.words(i.status))
        val wss = VaultCourier.relayUrl(i.relay) ?: throw KeyFailure("The KEY named no vault relay.")
        step("Fetching the relay's copy")
        val copy = VaultRelay.fetchBackup(wss, i.pubkey.hex())
        val bytes = (copy ?: "").toByteArray(Charsets.UTF_8)
        log(if (copy == null) "relay ${i.relay}: no backup there" else "relay ${i.relay}: backup of ${bytes.size} bytes")
        var offset = 0; var last: VaultCourier.PutState? = null
        do {
            val n = minOf(VaultCourier.PUT_CHUNK, bytes.size - offset)
            val body = VaultCourier.putBody(bytes.size, offset, bytes.copyOfRange(offset, offset + n))
            val a = ch.request(AppChannel.C_VAULT_PUT, body, timeoutMs = 12_000)
            refusal(a)?.let { throw KeyFailure(it) }
            last = if (a.rsp == AppChannel.R_VAULT_PUT) VaultCourier.parsePut(a.body) else null
            if (last == null) throw KeyFailure("The KEY's answer to the vault copy couldn't be read.")
            offset += n
            step("Checking (${if (bytes.isEmpty()) 100 else offset * 100 / bytes.size}%)")
        } while (offset < bytes.size)
        step("The KEY is checking the copy")
        var polls = 0
        while (last!!.state == 2 && polls < 60) {
            delay(1000); polls++
            val a2 = ch.request(AppChannel.C_VAULT_PUT, VaultCourier.putBody(bytes.size, bytes.size, ByteArray(0)), timeoutMs = 8000)
            refusal(a2)?.let { throw KeyFailure(it) }
            last = if (a2.rsp == AppChannel.R_VAULT_PUT) VaultCourier.parsePut(a2.body) else null
            if (last == null) throw KeyFailure("The KEY's answer to the vault copy couldn't be read.")
        }
        if (last!!.state != 1) throw KeyFailure("The KEY didn't finish checking the relay's copy.")
        return Triple(last!!.result, last!!.added, last!!.removed)
    }

    suspend fun backup(ch: KeyChannel, log: (String) -> Unit, step: (String) -> Unit): VaultOutcome {
        val i: AppChannel.VaultInfo
        val wss: String
        try {
            i = info(ch)
            if (i.status != 0 && i.status != 11) return VaultOutcome.Failed(VaultCourier.words(i.status))
            wss = VaultCourier.relayUrl(i.relay) ?: return VaultOutcome.Failed("The KEY named no vault relay.")
            val (result, added, removed) = restore(ch, i, log, step)
            log("KEY merged the relay's copy: result $result, $added added, $removed removed")
            if (result != 0 && result != 11 && result != 19) return VaultOutcome.Failed(VaultCourier.words(result))
        } catch (e: KeyFailure) {
            return VaultOutcome.Failed(e.text)
        }
        // 3. the signed frame, in chunks; a dropped link costs a retry, not the run.
        var frame = ByteArray(0); var total = -1; var offset = 0; var busy = 0; var drops = 0
        var problem: String? = null
        step("Signing on the KEY")
        while (total < 0 || offset < total) {
            val a: AppChannel.Answer
            try {
                a = ch.request(AppChannel.C_VAULT_GET, VaultCourier.getBody(offset), timeoutMs = 30_000)
            } catch (e: Exception) {
                drops++
                log("VAULT_GET at $offset failed ($e); try $drops of 3")
                if (drops >= 3) { problem = "The link to the KEY kept dropping while the backup came across."; break }
                frame = ByteArray(0); total = -1; offset = 0; delay(1000); continue
            }
            if (a.rsp == AppChannel.R_ERR && a.body.firstOrNull()?.toInt()?.and(0xFF) == 0x06) {
                busy++
                if (busy >= 15) { problem = "The KEY didn't finish signing the backup."; break }
                delay(1000); continue
            }
            refusal(a)?.let { problem = it }
            if (problem != null) break
            val g = if (a.rsp == AppChannel.R_VAULT_GET) VaultCourier.parseGet(a.body) else null
            if (g == null) { problem = "The KEY's backup chunk couldn't be read."; break }
            if (g.status != 0) return VaultOutcome.Failed(VaultCourier.words(g.status))
            if (g.offset != offset || g.total <= 0 || g.total > 400_000) { problem = "The KEY's backup chunks came out of order."; break }
            if (g.data.isEmpty()) { problem = "The KEY sent an empty backup chunk."; break }
            total = g.total
            frame += g.data
            offset = frame.size
            step("Signing (${offset * 100 / total}%)")
        }
        var text: String? = null
        if (problem == null) {
            text = String(frame, Charsets.UTF_8)
            if (!text.startsWith("[\"EVENT\"")) { problem = "The KEY's backup frame isn't a relay message."; text = null }
            else log("signed backup from the KEY: ${frame.size} bytes")
        }
        // 4. publish
        var ok: Pair<Boolean, String>? = null
        if (text != null) { step("Handing it to the relay"); ok = VaultRelay.publish(wss, text) }
        // 5. report, always: 1 taken, 0 refused, 2 not reached or never sent.
        val okByte = if (ok == null) 2 else if (ok.first) 1 else 0
        var message = ""
        if (ok != null && !ok.first) message = ok.second
        if (problem != null) message = "app: $problem"
        var told = false
        for (attempt in 1..3) {
            if (told) break
            try {
                val d = ch.request(AppChannel.C_VAULT_DONE, VaultCourier.doneBody(okByte, message), timeoutMs = 10_000)
                refusal(d)?.let { log("VAULT_DONE refused: $it") }
                told = true
            } catch (e: Exception) {
                log("VAULT_DONE try $attempt failed: $e"); delay(1500)
            }
        }
        log("VAULT_DONE [$okByte] ${if (told) "sent" else "NOT delivered"}")
        if (problem != null) return VaultOutcome.Failed(problem)
        if (ok == null) return VaultOutcome.Failed("The vault relay couldn't be reached. The KEY keeps the backup pending.")
        if (!ok.first) return VaultOutcome.Failed("The relay refused the backup: " + ok.second)
        log("relay ${i.relay}: OK")
        val after = try { info(ch) } catch (e: Exception) { null }
        return VaultOutcome.BackedUp(after?.records ?: i.records, after?.lastBackup ?: 0)
    }

    suspend fun restoreOnly(ch: KeyChannel, log: (String) -> Unit, step: (String) -> Unit): VaultOutcome {
        return try {
            val i = info(ch)
            val (result, added, removed) = restore(ch, i, log, step)
            VaultOutcome.Restored(added, removed, result)
        } catch (e: KeyFailure) {
            VaultOutcome.Failed(e.text)
        }
    }
}
