// ImportRun.kt - drives the KEY's import window (BEGIN, the PIN on the KEY, the
// items back to back, STATUS by position, END always). The Android twin of the
// iPhone app's importSteps. The plan and parsing are in the protocol module
// (VaultImport); this is the loop only.
package io.favillakey.app

import io.favillakey.protocol.AppChannel
import io.favillakey.protocol.KeyChannel
import io.favillakey.protocol.KeyFailure
import io.favillakey.protocol.VaultImport
import io.favillakey.protocol.u8
import kotlinx.coroutines.delay

sealed class ImportPhase {
    object Pin : ImportPhase()
    data class Sending(val done: Int, val of: Int) : ImportPhase()
    data class Finished(val saved: Int, val kept: List<String>, val failed: List<VaultImport.Skipped>, val note: String) : ImportPhase()
    data class Failed(val why: String) : ImportPhase()
}

object ImportRun {
    private fun refusal(a: AppChannel.Answer): String =
        if (a.rsp == AppChannel.R_ERR && a.body.isNotEmpty()) AppChannel.pwStatusText(a.body.u8(0))
        else "The KEY answered with something this app doesn't know (0x%02X).".format(a.rsp)

    private suspend fun status(ch: KeyChannel): VaultImport.Status? {
        val a = ch.request(AppChannel.C_IMPORT_STATUS, ByteArray(0), timeoutMs = 6000)
        if (a.rsp != AppChannel.R_ACK) return null
        return VaultImport.parseStatus(a.body)
    }

    /** IMPORT_END, retried while items are still being sealed; the KEY's counts. */
    private suspend fun end(ch: KeyChannel): Pair<Int, Int>? {
        repeat(30) {
            val e = try { ch.request(AppChannel.C_IMPORT_END, ByteArray(0), timeoutMs = 8000) } catch (ex: Exception) { return null }
            if (e.rsp == AppChannel.R_ACK && e.body.firstOrNull()?.toInt()?.and(0xFF) == 0x06) { delay(1000); return@repeat }
            if (e.rsp == AppChannel.R_ACK && e.body.size >= 5) return (e.body.u8(1) or (e.body.u8(2) shl 8)) to (e.body.u8(3) or (e.body.u8(4) shl 8))
            return null
        }
        return null
    }

    /** Run the whole import. `stopped()` lets the caller stop (sheet closed). */
    suspend fun run(ch: KeyChannel, items: List<VaultImport.Item>, stopReason: () -> String?, phase: (ImportPhase) -> Unit): ImportPhase {
        var began = false
        try {
            // BEGIN, then the PIN on the KEY.
            val b = ch.request(AppChannel.C_IMPORT_BEGIN, ByteArray(0), timeoutMs = 8000)
            if (b.rsp == AppChannel.R_ERR) {
                val st = b.body.firstOrNull()?.toInt()?.and(0xFF) ?: 0xFF
                return ImportPhase.Failed(when (st) {
                    0x04 -> "Import works in VAULT mode. On the KEY choose VAULT, enter the VAULT PIN, and leave it on its home screen."
                    0x07 -> "This KEY can't import from the app yet: it needs firmware 11bh."
                    else -> AppChannel.pwStatusText(st)
                })
            }
            if (b.rsp != AppChannel.R_ACK || b.body.isEmpty()) return ImportPhase.Failed("The KEY's answer couldn't be read.")
            val bst = b.body.u8(0)
            if (bst != 0x00) return ImportPhase.Failed(VaultImport.beginText(bst))
            began = true
            phase(ImportPhase.Pin)

            var opened = false
            for (i in 0 until 110) {
                stopReason()?.let { end(ch); return ImportPhase.Failed("Stopped: $it.") }
                delay(1000)
                val t = status(ch) ?: continue
                if (t.state == 1) continue
                if (t.state == 2 || t.state == 3) { opened = true; break }
                began = t.state != 4
                end(ch)
                return ImportPhase.Failed(VaultImport.reasonText(t.reason, t.state == 4))
            }
            if (!opened) { end(ch); return ImportPhase.Failed("No PIN on the KEY in time.") }

            // The items, back to back. order[k] is the item index of the k-th queued item.
            val order = ArrayList<Int>()
            val result = arrayOfNulls<Int>(items.size)
            val refused = ArrayList<VaultImport.Skipped>()
            var stopped = ""
            var lastPoll = 0L
            var doneSeen = 0

            fun absorb(t: VaultImport.Status) {
                if (!t.ext) return
                val first = t.done - t.results.size
                for ((i, r) in t.results.withIndex()) if (first + i in 0 until order.size) result[order[first + i]] = r
                if (t.done > doneSeen) doneSeen = t.done
                phase(ImportPhase.Sending(minOf(doneSeen + refused.size, items.size), items.size))
            }
            suspend fun poll(): VaultImport.Status? {
                lastPoll = System.currentTimeMillis()
                val t = status(ch) ?: return null
                if (!t.ext) throw KeyFailure("This KEY's firmware is older than 11bh. Update the KEY, then import again.")
                absorb(t); return t
            }

            phase(ImportPhase.Sending(0, items.size))
            itemLoop@ for ((n, it) in items.withIndex()) {
                var tries = 0
                while (true) {
                    val stopWhy = stopReason()
                    if (stopWhy != null) { stopped = "Stopped: $stopWhy."; break@itemLoop }
                    if (System.currentTimeMillis() - lastPoll > 900) {
                        val t = poll()
                        if (t != null && (t.state == 4 || t.state == 5)) { stopped = VaultImport.reasonText(t.reason, true); break@itemLoop }
                    }
                    val a = ch.request(AppChannel.C_IMPORT_ITEM, it.body(), timeoutMs = 8000)
                    if (a.rsp == AppChannel.R_ERR) { stopped = refusal(a); break@itemLoop }
                    val st = a.body.firstOrNull()?.toInt()?.and(0xFF) ?: 0xFF
                    if (st == 0x00) { order.add(n); break }
                    if (st == 0x06) { tries++; if (tries > 200) { stopped = "The KEY stopped taking items."; break@itemLoop }; delay(300); continue }
                    if (st == 0x14) { val t = poll(); stopped = t?.let { VaultImport.reasonText(it.reason, true) } ?: "The import window had closed."; break@itemLoop }
                    refused.add(VaultImport.Skipped(it.label + (if (it.kind == VaultImport.Kind.CODE) ", code" else ""), VaultImport.itemText(st)))
                    if (st == 0x10) { stopped = "The KEY is full, passkeys and passwords together."; break@itemLoop }
                    break
                }
            }

            // Wait for the queued ones to finish (or the window to close).
            var lastProgress = System.currentTimeMillis()
            var seenAt = doneSeen
            while (doneSeen < order.size) {
                if (stopped.isEmpty()) stopReason()?.let { stopped = "Stopped: $it." }
                if (stopped.isNotEmpty() && stopReason() != null) break
                if (System.currentTimeMillis() - lastProgress > 30_000) { if (stopped.isEmpty()) stopped = "The KEY stopped answering the import."; break }
                delay(700)
                val t = poll()
                if (doneSeen > seenAt) { seenAt = doneSeen; lastProgress = System.currentTimeMillis() }
                if (t != null && (t.state == 4 || t.state == 5)) { if (stopped.isEmpty()) stopped = VaultImport.reasonText(t.reason, true); break }
            }

            val counts = end(ch)
            began = false

            var saved = 0; val kept = ArrayList<String>(); val failed = ArrayList(refused)
            for ((k, idx) in order.withIndex()) {
                val it = items[idx]; val label = it.label + (if (it.kind == VaultImport.Kind.CODE) ", code" else "")
                when (val r = result[idx]) {
                    0x00 -> saved++
                    VaultImport.KEPT_RESULT -> kept.add(label)
                    null -> failed.add(VaultImport.Skipped(label, if (k >= doneSeen) "not finished: the import stopped" else "no result seen from the KEY"))
                    else -> failed.add(VaultImport.Skipped(label, VaultImport.itemText(r)))
                }
            }
            val unsent = items.size - order.size - refused.size
            if (unsent > 0) failed.add(VaultImport.Skipped("$unsent not sent", stopped.ifEmpty { "the import stopped" }))
            return ImportPhase.Finished(counts?.first ?: saved, kept, failed, stopped)
        } catch (e: KeyFailure) {
            if (began) try { end(ch) } catch (ex: Exception) {}
            return ImportPhase.Failed(e.text)
        } catch (e: Exception) {
            if (began) try { end(ch) } catch (ex: Exception) {}
            return ImportPhase.Failed("Something went wrong during the import (${e.javaClass.simpleName}).")
        }
    }
}
