// KeyChannel.kt - one app-channel session with the KEY, with no Bluetooth in
// it: the link underneath is a KeyWire (the phone's Bluetooth in the app, a
// pretend KEY in the tests). The twin of the iPhone app's Shared/KeySession.swift.
//
// After every connect, before anything else: TIME (the protocol doc). Then any
// number of requests, one at a time.
package io.favillakey.protocol

import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout

/** The link under the channel: writes to 8F1A0005. Notifications from 8F1A0006 are fed to onNotify. */
interface KeyWire {
    /** Whole 64-byte reports that fit one write (1 to 8). */
    val perWrite: Int
    suspend fun write(value: ByteArray)
}

/** The request counter: it only has to rise, across everything that talks to the KEY. */
interface CounterStore {
    fun next(): Long
    fun raiseAbove(floor: Long)
}

/** Something to tell the owner, in a sentence. */
open class KeyFailure(val text: String) : Exception(text)
/** The KEY refused without a MAC: [0xBF][cmd][status]. 0x08 and 0x0A mean the pairing is gone on the KEY. */
class KeyRefused(val cmd: Int, val status: Int) : KeyFailure(AppChannel.statusText(status))

private const val HEALTH_NOT_TAKEN = "The KEY didn't accept the breach list, nothing was checked."

class KeyChannel(
    private val wire: KeyWire,
    val creds: Credentials,
    private val counter: CounterStore,
    private val now: () -> Long = { System.currentTimeMillis() / 1000 },
) {
    private class Pending(val cmd: Int, val ctr: Long) { val inbox = Channel<AppChannel.Answer>(Channel.UNLIMITED) }

    private val reasm = AppChannel.Reassembler(AppChannel.MSG_MAX_API)
    private val one = Mutex()
    @Volatile private var current: Pending? = null
    @Volatile private var closed: String? = null

    /** Called when an answer passes the MAC: only this phone's KEY holds the key that needs. */
    var onTrusted: (() -> Unit)? = null
    var log: ((String) -> Unit)? = null
    /** The KEY's vault asks heard on this session (0xBB nudge, firmware issue
     *  #131): bit0 back up, bit1 restore. Only the main app reads it; the sign-in
     *  sheet leaves it alone. */
    @Volatile var vaultAsk: Int = 0
    /** A nudge said the KEY scanned another app's sign-in code (11js, bit3 of the third byte): the app
     *  asks BUNKER_SCANNED before its next poll. Called on the notification's thread. */
    @Volatile var onScanned: (() -> Unit)? = null

    /** Feed one notification from 8F1A0006. Any thread. */
    fun onNotify(value: ByteArray) {
        val msgs = try { synchronized(reasm) { reasm.feed(value) } } catch (e: AppChannel.ReassemblyFailure) {
            synchronized(reasm) { reasm.reset() }; return
        }
        for (m in msgs) received(m)
    }

    private fun received(m: ByteArray) {
        val p = current
        try {
            val a = AppChannel.open(m, creds)
            onTrusted?.invoke()
            if (a.rsp == AppChannel.R_NUDGE) {      // unsolicited, counter 0: never an answer to a request
                val bits = VaultCourier.nudgeAsk(a.body)
                if (bits != 0) { vaultAsk = vaultAsk or bits; log?.invoke("nudge: vault asks %02x".format(bits)) }
                if (Bunker.decodeNudge(a.body)?.scanned == true) { log?.invoke("nudge: the KEY scanned an app's code"); onScanned?.invoke() }
                return
            }
            if (p != null && a.ctr == p.ctr) p.inbox.trySend(a)
        } catch (e: AppChannel.Unauthenticated) {
            if (p != null && e.cmd == p.cmd) {
                log?.invoke("refused %02x: %02x".format(e.cmd, e.status))
                p.inbox.close(KeyRefused(e.cmd, e.status))
            }
        } catch (e: Exception) {
            // Another client's message on the shared characteristic, or noise: not ours.
        }
    }

    /** The link has gone: whoever is waiting hears it now. */
    fun linkClosed(why: String = "The link to the KEY closed.") {
        closed = why
        current?.inbox?.close(KeyFailure(why))
    }

    /** Set the KEY's clock. A KEY that does not answer is not a reason to stop. */
    suspend fun start() {
        try {
            request(AppChannel.C_TIME, AppChannel.timeBody(now()), timeoutMs = 2500)
            log?.invoke("clock set")
        } catch (e: KeyRefused) {
            throw e                        // not paired any more: the caller shows the pairing page
        } catch (e: KeyFailure) {
            log?.invoke("no TIME answer, going on")
        }
    }

    /** One request; the first answer whatever its type (the caller checks it).
     *  A replay refusal raises the counter and sends once more. */
    suspend fun request(cmd: Int, body: ByteArray = ByteArray(0), timeoutMs: Long = 6000): AppChannel.Answer = one.withLock {
        var a = once(cmd, body, timeoutMs)
        if (a.rsp == AppChannel.R_ERR) {
            val floor = AppChannel.replayFloor(a.body)
            if (floor != null) {
                counter.raiseAbove(floor)
                a = once(cmd, body, timeoutMs)
            }
        }
        AppChannel.unsealAck(a, cmd, creds)
    }

    /** A further answer to the request that `first` answered (FILL and TYPE_LOGIN
     *  answer twice; CTAP sends keepalives before its answer). */
    suspend fun later(first: AppChannel.Answer, timeoutMs: Long): AppChannel.Answer {
        val p = current
        if (p == null || p.ctr != first.ctr) throw KeyFailure("The KEY's answer is no longer waited for.")
        return take(p, timeoutMs)
    }

    /** Keep taking answers to `first`'s request until one is not a keepalive. */
    suspend fun afterKeepalives(first: AppChannel.Answer, timeoutMs: Long, onKeepalive: (Int) -> Unit = {}): AppChannel.Answer {
        var a = first
        while (a.rsp == AppChannel.R_KEEPALIVE) {
            onKeepalive(if (a.body.isEmpty()) 0 else a.body.u8(0))
            a = later(a, timeoutMs)
        }
        return a
    }

    private suspend fun once(cmd: Int, body: ByteArray, timeoutMs: Long): AppChannel.Answer {
        closed?.let { throw KeyFailure(it) }
        val ctr = counter.next()
        val msg = AppChannel.request(cmd, creds, ctr, body)
        if (msg.size > AppChannel.MSG_MAX_API) throw KeyFailure("The request is too large for the KEY.")
        val p = Pending(cmd, ctr)
        current = p
        for (w in AppChannel.writes(msg, wire.perWrite, AppChannel.MSG_MAX_API)) wire.write(w)
        return take(p, timeoutMs)
    }

    private suspend fun take(p: Pending, timeoutMs: Long): AppChannel.Answer = try {
        withTimeout(timeoutMs) { p.inbox.receive() }
    } catch (e: TimeoutCancellationException) {
        log?.invoke("no answer to %02x ctr %d".format(p.cmd, p.ctr))
        throw KeyFailure("The KEY didn't answer.")
    } catch (e: ClosedReceiveChannelException) {
        throw KeyFailure(closed ?: "The link to the KEY closed.")
    }

    // ---- The requests the app makes, as whole exchanges

    suspend fun hello(): AppChannel.Hello {
        val a = request(AppChannel.C_HELLO)
        return (if (a.rsp == AppChannel.R_HELLO) AppChannel.parseHello(a.body) else null) ?: throw refusal(a)
    }

    /** FILL: the KEY shows the site, the owner picks the login and presses ENTER. */
    suspend fun fill(site: String, user: String = "", onAsking: () -> Unit = {}): AppChannel.Login {
        val ack = request(AppChannel.C_FILL, AppChannel.fillBody(site, user))
        if (ack.rsp == AppChannel.R_ERR) throw refusal(ack)
        var a = ack
        if (ack.rsp == AppChannel.R_ACK) {
            val st = if (ack.body.isEmpty()) 0xFF else ack.body.u8(0)
            if (st != 0x00) throw KeyFailure(AppChannel.fillStatusText(st))
            onAsking()
            a = later(ack, 125_000)        // the KEY holds a FILL for 120 s
        }
        if (a.rsp != AppChannel.R_LOGIN) throw refusal(a)
        try { return AppChannel.parseFill(a.body) } catch (e: BodyStatus) { throw KeyFailure(AppChannel.fillStatusText(e.status)) } catch (e: BodyMalformed) {
            throw KeyFailure("The KEY's answer couldn't be read.")
        }
    }

    /** One CTAP2 request through the app channel: keepalives, then the encrypted reply ([status][CBOR]). */
    suspend fun ctap(request: ByteArray, onWaiting: () -> Unit = {}): ByteArray {
        if (request.size > Ctap.MAX_BODY) throw KeyFailure("The passkey request is too large for the KEY.")
        val first = request(AppChannel.C_CTAP, request, timeoutMs = 10_000)
        var told = false
        val a = afterKeepalives(first, 125_000) { if (it == 0x02 && !told) { told = true; onWaiting() } }
        if (a.rsp != AppChannel.R_CTAP) throw refusal(a)
        return a.body
    }

    suspend fun cancel() { try { request(AppChannel.C_CANCEL, timeoutMs = 300) } catch (e: KeyFailure) { /* it has no answer */ } }

    /** The whole account list. `flags`: 0x07 websites, 0x03 dates, 0x01 health; a KEY ignores bits it does not know. */
    suspend fun list(onProgress: (Int, Int) -> Unit = { _, _ -> }): List<AppChannel.ListEntry> {
        val all = ArrayList<AppChannel.ListEntry>()
        while (true) {
            val a = request(AppChannel.C_LIST, AppChannel.listBody(all.size, health = true, dated = true, websites = true), timeoutMs = 15_000)
            if (a.rsp != AppChannel.R_LIST) throw refusal(a)
            val page = try { AppChannel.parseList(a.body) } catch (e: BodyStatus) { throw KeyFailure(AppChannel.pwStatusText(e.status)) } catch (e: BodyMalformed) {
                throw KeyFailure("The KEY's list couldn't be read.")
            }
            all.addAll(page.entries)
            onProgress(all.size, page.total)
            if (!page.more || page.entries.isEmpty() || all.size > 4096) return all
        }
    }

    suspend fun listState(): ByteArray {
        val a = request(AppChannel.C_LIST_STATE)
        if (a.rsp != AppChannel.R_LIST_STATE) throw refusal(a)
        try { return AppChannel.parseListState(a.body) } catch (e: BodyStatus) { throw KeyFailure(AppChannel.pwStatusText(e.status)) }
    }

    suspend fun find(site: String): AppChannel.FindPage {
        val a = request(AppChannel.C_FIND, AppChannel.findBody(site))
        if (a.rsp != AppChannel.R_FIND) throw refusal(a)
        try { return AppChannel.parseFind(a.body) } catch (e: BodyStatus) { throw KeyFailure(AppChannel.pwStatusText(e.status)) }
    }

    /** SHOW an entry on the KEY's screen so the owner can sign in on the site
     *  with the KEY in hand (0x43 -> R_ACK [status]). Returns null when the
     *  entry is on the KEY's screen, or a message to show when it isn't. */
    suspend fun show(id: ByteArray?): String? {
        if (id == null) return "This KEY can't put an entry on its screen yet (firmware 11s)."
        val a = request(AppChannel.C_SHOW, id, timeoutMs = 8000)
        if (a.rsp == AppChannel.R_ERR) return AppChannel.pwStatusText(a.body.firstOrNull()?.toInt()?.and(0xFF) ?: 0xFF)
        if (a.rsp != AppChannel.R_ACK || a.body.isEmpty()) return "The KEY's answer couldn't be read."
        return when (val st = a.body.u8(0)) {
            0x00 -> null
            0x03 -> "The KEY has no entry with that id any more. Refresh the list."
            0x05 -> "Your KEY is locked. Enter the VAULT PIN on the KEY."
            else -> AppChannel.statusText(st)
        }
    }

    /** Voice sign-in (TYPE_LOGIN, 0x51): the spoken name to the KEY, which finds
     *  the login and types it on the computer. Nothing of the login comes back.
     *  Returns (typed, message). */
    suspend fun typeLogin(name: String): Pair<Boolean, String> {
        val ack = request(AppChannel.C_TYPE_LOGIN, AppChannel.fillBody(name), timeoutMs = 8000)
        if (ack.rsp == AppChannel.R_ERR && ack.body.isNotEmpty()) return false to AppChannel.typeLoginAck(ack.body.u8(0))
        if (ack.rsp != AppChannel.R_ACK || ack.body.isEmpty()) return false to "Voice sign-in needs KEY firmware 11gk or later."
        val st = ack.body.u8(0)
        if (st != 0x00) return false to (if (st == 0x07) "Voice sign-in needs KEY firmware 11gk or later, or the KEY couldn't read the name." else AppChannel.typeLoginAck(st))
        val r = later(ack, 75_000)
        if (r.rsp != AppChannel.R_LOGIN || r.body.isEmpty()) return false to "The KEY's answer couldn't be read. Try again."
        val out = r.body.u8(0)
        return (out == 0x01) to AppChannel.typeLoginText(out, name)
    }

    /** FOLDER_OPEN over Bluetooth: send the challenges, then poll for the KEY's
     *  answers once the owner presses ENTER (VAULT PIN in). Returns the answers,
     *  or throws. Mirrors the iPhone app's folderAnswers. */
    suspend fun folderOpen(challenges: List<ByteArray>, onAsking: () -> Unit = {}): List<ByteArray> {
        val body = SealedFolder.openBody(challenges) ?: throw KeyFailure("The folder's challenge is damaged.")
        val a = request(SealedFolder.C_OPEN, body, timeoutMs = 8000)
        val st = a.body.firstOrNull()?.toInt()?.and(0xFF) ?: 0xFF
        if (a.rsp == AppChannel.R_ERR && st == 0x07) throw KeyFailure("This KEY's firmware has no sealed folder yet. It needs KEY 11ic or later, with G0 v28.")
        if (st != 0x00) throw KeyFailure(if (a.rsp == AppChannel.R_ERR) AppChannel.statusText(st) else SealedFolder.openStatusText(st))
        onAsking()
        for (i in 0 until 165) {
            delay(1000)
            val r = request(SealedFolder.C_RESULT, ByteArray(0), timeoutMs = 6000)
            val res = (if (r.rsp == SealedFolder.R_RESULT) SealedFolder.parseResult(r.body) else null)
                ?: throw KeyFailure("The KEY's answer couldn't be read.")
            when (res) {
                is SealedFolder.Outcome.Asking -> continue
                is SealedFolder.Outcome.Done -> {
                    if (res.answers.size != challenges.size) throw KeyFailure("The KEY answered for a different number of challenges.")
                    return res.answers
                }
                is SealedFolder.Outcome.Refused -> throw KeyFailure("Not opened: DECLINE was pressed on the KEY, or the KEY locked.")
                is SealedFolder.Outcome.TimedOut -> throw KeyFailure("Not opened: the KEY stopped waiting for ENTER.")
                is SealedFolder.Outcome.Nothing -> throw KeyFailure("The KEY has no answer waiting. Try again.")
            }
        }
        throw KeyFailure("The KEY did not answer in time.")
    }

    suspend fun otp(site: String): String {
        val a = request(AppChannel.C_OTP, AppChannel.otpBody(site, now()), timeoutMs = 30_000)
        if (a.rsp != AppChannel.R_OTP) throw refusal(a)
        try { return AppChannel.parseOtp(a.body) } catch (e: BodyStatus) { throw KeyFailure(AppChannel.fillStatusText(e.status)) }
    }

    /** OTP's own answer, for a caller with its own words for each refusal (the browser link's code page). */
    suspend fun otpRaw(site: String): AppChannel.Answer = request(AppChannel.C_OTP, AppChannel.otpBody(site, now()), timeoutMs = 35_000)

    /** ASSESS: have the KEY score up to [limit] entries it has never scored
     *  (24 per unlock). Returns opening (scoring now) and unseen (never scored),
     *  or null when this KEY has no ASSESS (before 11ab) or it refused softly. */
    class Assessed(val opening: Int, val unseen: Int)
    suspend fun assess(limit: Int = 24): Assessed? {
        val a = request(AppChannel.C_ASSESS, byteArrayOf(limit.toByte()), timeoutMs = 10_000)
        if (a.rsp == AppChannel.R_ACK && a.body.size >= 4 && a.body.u8(0) == 0x00)
            return Assessed(a.body.u8(1), a.body.u8(2) or (a.body.u8(3) shl 8))
        if (a.rsp == AppChannel.R_ERR && a.body.isNotEmpty()) {
            val st = a.body.u8(0)
            if (st != 0x07 && st != 0x04) throw KeyFailure(AppChannel.pwStatusText(st))
        }
        return null
    }

    /** One HEALTH round: send a bucket body (or empty to read progress). */
    suspend fun health(body: ByteArray = ByteArray(0)): AppChannel.HealthPage =
        healthOrNull(body) ?: throw KeyFailure(HEALTH_NOT_TAKEN)

    /** null = the KEY answered 0x07 to a bucket part: it took no verdict from it (issue #73). */
    private suspend fun healthOrNull(body: ByteArray): AppChannel.HealthPage? {
        val a = request(AppChannel.C_HEALTH, body, timeoutMs = 20_000)
        if (a.rsp == AppChannel.R_ERR && a.body.firstOrNull()?.toInt()?.and(0xFF) == 0x07 && body.isNotEmpty()) return null
        if (a.rsp == AppChannel.R_ERR) throw refusal(a)
        if (a.rsp != AppChannel.R_HEALTH) throw KeyFailure("This KEY doesn't have the breach check yet (firmware 11s).")
        try { return AppChannel.parseHealth(a.body) } catch (e: BodyStatus) { throw KeyFailure(AppChannel.pwStatusText(e.status)) }
    }

    /** 11il (firmware issue #143): lines go as their first 5 bytes until this
     *  KEY refuses that form; then 18 bytes for the rest of the session. */
    var healthShort = true
        private set

    /** One whole breach list to the KEY, in parts: (still pending, parts sent).
     *  A list under HEALTH_MIN lines is never sent (issue #73). */
    suspend fun healthBucket(prefix: String, suffixes: List<String>): Pair<Int, Int> {
        while (true) {
            val short = healthShort
            val parts = AppChannel.healthParts(prefix, suffixes, short) ?: throw KeyFailure(AppChannel.hibpUnreached)
            var left = 0; var again = false
            for ((i, body) in parts.withIndex()) {
                val page = healthOrNull(body)
                if (page == null) {
                    if (!AppChannel.healthFallsBack(short, i, true)) throw KeyFailure(HEALTH_NOT_TAKEN)
                    log?.invoke("the KEY doesn't take short breach lines (before 11il): 18 bytes a line from here")
                    healthShort = false; again = true
                    break
                }
                left = page.pending
            }
            if (!again) return Pair(left, parts.size)
        }
    }

    suspend fun genPw(body: ByteArray = AppChannel.genPwBody()): String {
        val a = request(AppChannel.C_GEN_PW, body, timeoutMs = 8000)
        if (a.rsp != AppChannel.R_GEN_PW) throw refusal(a)
        try { return AppChannel.parseGenPw(a.body) } catch (e: BodyStatus) { throw KeyFailure(AppChannel.genPwStatusText(e.status)) }
    }

    suspend fun dupCount(): AppChannel.DupCount {
        val a = request(AppChannel.C_DUP_COUNT, timeoutMs = 10_000)
        if (a.rsp != AppChannel.R_DUP_COUNT) throw refusal(a)
        try { return AppChannel.parseDupCount(a.body) } catch (e: BodyStatus) { throw KeyFailure(AppChannel.dupTidyAck(e.status)) }
    }

    /** A request the KEY answers 0xB1 [status] to and then asks the owner about
     *  (PW_SAVE, PW_DELETE, DUP_TIDY, PW_ALSO, PW_MERGE): the status at once. */
    suspend fun ask(cmd: Int, body: ByteArray = ByteArray(0)): Int {
        val a = request(cmd, body, timeoutMs = 8000)
        if (a.rsp != AppChannel.R_ACK || a.body.isEmpty()) throw refusal(a)
        return a.body.u8(0)
    }

    /** PW_RESULT, once. */
    suspend fun pwResult(): AppChannel.PwResult {
        val a = request(AppChannel.C_PW_RESULT)
        return (if (a.rsp == AppChannel.R_ACK) AppChannel.parsePwResult(a.body) else null) ?: throw refusal(a)
    }

    private fun refusal(a: AppChannel.Answer): KeyFailure {
        if (a.rsp == AppChannel.R_ERR && a.body.isNotEmpty()) return KeyFailure(AppChannel.pwStatusText(a.body.u8(0)))
        return KeyFailure("The KEY answered with something this app doesn't know (0x%02X).".format(a.rsp))
    }
}

/** PAIR THE APP: the exchange that makes the channel key. It has the link to itself. */
class KeyPairing(private val wire: KeyWire, private val pairing: Pairing = Pairing.fresh()) {
    private val reasm = AppChannel.Reassembler(AppChannel.MSG_MAX)
    private val inbox = Channel<ByteArray>(Channel.UNLIMITED)

    fun onNotify(value: ByteArray) {
        val msgs = try { reasm.feed(value) } catch (e: AppChannel.ReassemblyFailure) { reasm.reset(); return }
        for (m in msgs) inbox.trySend(m)
    }

    fun linkClosed() { inbox.close(KeyFailure("The KEY dropped the link.")) }

    private suspend fun send(msg: ByteArray) { for (w in AppChannel.writes(msg, wire.perWrite)) wire.write(w) }

    private suspend fun next(rsp: Int, forCmd: Int, timeoutMs: Long, late: String): ByteArray {
        try {
            return withTimeout(timeoutMs) {
                var found: ByteArray? = null
                while (found == null) {
                    val m = inbox.receive()
                    if (m.size == 3 && m.u8(0) == AppChannel.R_ERR && m.u8(1) == forCmd) throw KeyFailure(pairStatusText(m.u8(2)))
                    if (m.u8(0) == rsp) found = m
                }
                found
            }
        } catch (e: TimeoutCancellationException) {
            throw KeyFailure(late)
        } catch (e: ClosedReceiveChannelException) {
            throw KeyFailure("The KEY dropped the link.")
        }
    }

    /** Runs the pairing. `onCode` is given the six digits to show ("123 456") while the
     *  owner compares them with the KEY and presses ENTER. Returns the credentials to keep. */
    suspend fun run(onCode: (String) -> Unit): Credentials {
        send(pairing.commit)
        val a0 = next(AppChannel.R_PAIR_KEY, AppChannel.PAIR_COMMIT, 8000, "The KEY didn't answer. Open Pair a phone on the KEY, then try again.")
        val d = try { pairing.derive(a0) } catch (e: Exception) { throw KeyFailure("The KEY's pairing answer couldn't be read.") }
        onCode(AppChannel.spaced(d.code))
        send(pairing.reveal)
        val a1 = next(AppChannel.R_PAIR_DONE, AppChannel.PAIR_REVEAL, 90_000, "Nobody pressed ENTER on the KEY in time. Try again.")
        val st = try { pairing.done(a1, d.creds) } catch (e: Exception) {
            throw KeyFailure("The KEY's answer didn't check out. Pairing was stopped; try again.")
        }
        if (st != 0x00) throw KeyFailure(AppChannel.statusText(st))
        return d.creds
    }

    companion object {
        fun pairStatusText(s: Int): String = when (s) {
            0x0A -> "Pair a phone isn't open on the KEY. On the KEY: ${KeyMenu.pairAPhone()}, then try again."
            0x06 -> "This pairing window has been used. Close Pair a phone on the KEY, open it again, then try again."
            else -> AppChannel.statusText(s)
        }
    }
}
