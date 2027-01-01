// SignerApps.kt - signing for other Nostr apps on this phone (NIP-55), with
// the KEY as the signer (firmware issues #181 and #182, KEY 11jg). Android
// only: iOS has no way for one app to sign for another.
//
// Each allowed app gets its own NIP-46 client key, held by Favilla. The KEY
// lets it in once (BUNKER_MINT 0x5C: ENTER on the KEY), and after that every
// request is a kind 24133 event from that client key, taken to the KEY with
// 0x3B and its reply collected with 0x3C. Nothing goes to a relay. The KEY's
// own rules (signing mode, read gate, rate limits, its Apps list) are untouched:
// the phone can only be stricter.
//
// What must hold (issue #181), and where it is held:
//  - the caller is who Android says, never what the request says: Nip55.decide
//    takes the package and certificate the app got from Android
//  - an app is remembered by package and signing certificate: SignerApp
//  - current_user must be the KEY's own pubkey: Nip55.isOwner
//  - every signed event is checked before it is handed over: Nip46Client.signed
//  - no event content, plaintext or ciphertext is logged or stored: nothing here
//    logs, and SignerApp holds no request
//
// Everything here is plain Kotlin and tested on Linux (SignerAppsTest).
package io.favillakey.protocol

import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

// MARK: - One more app on the phone: BUNKER_MINT, BUNKER_MINT_RESULT, BUNKER_REVOKE

object SignerMint {
    const val C_MINT = 0x5C
    const val C_RESULT = 0x5D
    const val C_REVOKE = 0x5E
    /** Encrypted: [state] (+ [shown] while asking, + [bunker key 32][secret 32 ASCII hex] when allowed). */
    const val R_RESULT = 0xC8
    const val OLD_FIRMWARE = "This KEY's firmware cannot add an app yet. It needs KEY 11jg or later."

    /** The name the KEY shows: printable ASCII, spaces folded, 23 bytes at most. A name with no letter or
     *  digit left (the KEY refuses it) gives way to the package name, its end kept. */
    fun label(name: String, pkg: String): ByteArray {
        fun clean(s: String) = s.map { if (it.code in 0x20..0x7E) it else ' ' }.joinToString("").trim().replace(Regex(" +"), " ")
        var s = clean(name)
        if (s.none { it.isLetterOrDigit() }) s = clean(pkg).takeLast(23)
        if (s.none { it.isLetterOrDigit() }) s = "app"
        return s.take(23).trim().toByteArray(Charsets.US_ASCII)
    }

    fun mintBody(label: ByteArray): ByteArray = byteArrayOf(label.size.toByte()) + label

    /** The 0xB1 status of BUNKER_MINT when it is not 0x00. */
    fun mintText(st: Int): String = when (st) {
        0x06 -> "Your KEY is busy, or a new app was declined a moment ago. Wait 15 seconds and try again."
        0x07 -> OLD_FIRMWARE
        0x0C -> "Your KEY already has 16 apps. Remove one on the KEY (NOSTR > Apps), then try again."
        else -> Bunker.refusal(st)
    }

    sealed class Result {
        /** shown: the question is on the KEY's screen. False: the KEY is in a menu. */
        data class Asking(val shown: Boolean) : Result()
        /** bunkerKey: 64 hex. secret: the 32 lower-case hex characters a bunker link would carry. */
        class Allowed(val bunkerKey: String, val secret: String) : Result()
        object Declined : Result()
        object TimedOut : Result()
        object Nothing : Result()
    }

    /** The decrypted 0xC8 body, or null when it is not one. */
    fun parseResult(b: ByteArray): Result? {
        if (b.isEmpty()) return null
        return when (b.u8(0)) {
            0x00 -> if (b.size == 2 && b.u8(1) <= 1) Result.Asking(b.u8(1) == 1) else null
            0x01 -> {
                // After BUNKER_ACCEPT (11jh, Sign in with Favilla) the bunker key alone follows: no secret,
                // the request brought its own.
                if (b.size == 33) return Result.Allowed(b.copyOfRange(1, 33).hex(), "")
                if (b.size != 65) return null
                val secret = String(b, 33, 32, Charsets.US_ASCII)
                if (!secret.all { it in '0'..'9' || it in 'a'..'f' }) return null
                Result.Allowed(b.copyOfRange(1, 33).hex(), secret)
            }
            0x02 -> if (b.size == 1) Result.Declined else null
            0x03 -> if (b.size == 1) Result.TimedOut else null
            0x04 -> if (b.size == 1) Result.Nothing else null
            else -> null
        }
    }

    /** BUNKER_MINT, then BUNKER_MINT_RESULT about once a second until the owner has answered on the KEY.
     *  The link is given once and wiped when the phone disconnects, so the connect that uses it has to
     *  follow in the same session. */
    suspend fun mint(
        caller: suspend (Int, ByteArray) -> AppChannel.Answer,
        label: ByteArray,
        onAsking: (shown: Boolean) -> Unit = {},
        pollMs: Long = 1000,
    ): Result.Allowed {
        val a = caller(C_MINT, mintBody(label))
        val st = a.body.firstOrNull()?.toInt()?.and(0xFF) ?: 0xFF
        if (a.rsp == AppChannel.R_ERR) throw KeyFailure(if (st == 0x07) OLD_FIRMWARE else Bunker.refusal(st))
        if (a.rsp != AppChannel.R_ACK) throw KeyFailure(OLD_FIRMWARE)
        if (st != 0x00) throw KeyFailure(mintText(st))
        onAsking(true)
        repeat(110) {                       // the KEY gives up at 60 s shown, 90 s never shown
            delay(pollMs)
            val r = caller(C_RESULT, ByteArray(0))
            if (r.rsp == AppChannel.R_ERR) throw KeyFailure(Bunker.refusal(r.body.firstOrNull()?.toInt()?.and(0xFF) ?: 0xFF))
            when (val res = if (r.rsp == R_RESULT) parseResult(r.body) else null) {
                is Result.Asking -> onAsking(res.shown)
                is Result.Allowed -> { if (res.secret.isEmpty()) throw KeyFailure("The KEY's answer couldn't be read. Try again."); return res }
                is Result.Declined -> throw KeyFailure("Not added: DECLINE was pressed on the KEY, or the KEY locked.")
                is Result.TimedOut -> throw KeyFailure("Not added: nobody pressed ENTER on the KEY in time.")
                is Result.Nothing -> throw KeyFailure("The KEY has no answer waiting. Try again.")
                null -> throw KeyFailure("The KEY's answer couldn't be read. Try again.")
            }
        }
        throw KeyFailure("Not added: nobody pressed ENTER on the KEY in time.")
    }

    /** BUNKER_REVOKE: true when the KEY removed the app, false when it had no such app. */
    suspend fun revoke(caller: suspend (Int, ByteArray) -> AppChannel.Answer, clientPub: ByteArray): Boolean {
        val a = caller(C_REVOKE, clientPub)
        val st = a.body.firstOrNull()?.toInt()?.and(0xFF) ?: 0xFF
        if (a.rsp == AppChannel.R_ERR) throw KeyFailure(if (st == 0x07) OLD_FIRMWARE else Bunker.refusal(st))
        if (a.rsp != AppChannel.R_ACK) throw KeyFailure(OLD_FIRMWARE)
        return when (st) { 0x00 -> true; 0x03 -> false; else -> throw KeyFailure(Bunker.refusal(st)) }
    }
}

// MARK: - The NIP-46 client: one request, one reply, by 0x3B and 0x3C

object Nip46Client {
    const val KIND = 24133

    /** A reply opened: the request id it answers, and a result or an error. */
    data class Reply(val id: String, val result: String?, val error: String?)

    /** {"id":..,"method":..,"params":[..]} sealed (NIP-44 v2) to the app's bunker key, as a signed kind
     *  24133 event from the app's client key. nonce is 32 random bytes, aux 32 more for the signature. */
    fun request(clientSecret: ByteArray, bunkerKey: String, id: String, method: String, params: List<String>, now: Int, nonce: ByteArray, aux: ByteArray): LinkEvent? {
        val to = runCatching { bunkerKey.unhex() }.getOrNull()?.takeIf { it.size == 32 } ?: return null
        val ck = Nip44.conversationKey(clientSecret, to) ?: return null
        val plain = "{\"id\":" + LinkEvent.quote(id) + ",\"method\":" + LinkEvent.quote(method) + ",\"params\":[" + params.joinToString(",") { LinkEvent.quote(it) } + "]}"
        val sealed = runCatching { Nip44.encrypt(plain, ck, nonce) }.getOrNull() ?: return null
        return LinkEvent.signed(clientSecret, now, KIND, listOf(listOf("p", bunkerKey.lowercase())), sealed, aux)
    }

    /** NIP-04, for a reply too long for NIP-44 (the KEY falls back to it past 65535 bytes). */
    fun nip04Decrypt(content: String, clientSecret: ByteArray, from: ByteArray): String? = runCatching {
        val parts = content.split("?iv=")
        if (parts.size != 2) return null
        val key = SchnorrEC.sharedX(clientSecret, from) ?: return null
        val c = Cipher.getInstance("AES/CBC/PKCS5Padding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(Base64.getDecoder().decode(parts[1])))
        String(c.doFinal(Base64.getDecoder().decode(parts[0])), Charsets.UTF_8)
    }.getOrNull()

    /** A relay message from the KEY (["EVENT",{...}]) as a reply for this client, or null: it must be a
     *  kind 24133 event signed by this app's bunker key and addressed to this client key. */
    fun open(message: String, clientSecret: ByteArray, bunkerKey: String): Reply? {
        val a = message.indexOf('{'); val b = message.lastIndexOf('}')
        if (a < 0 || b <= a || !message.trimStart().startsWith("[")) return null
        val ev = LinkEvent.fromJson(message.substring(a, b + 1)) ?: return null
        val mine = SchnorrEC.xonly(clientSecret)?.hex() ?: return null
        if (ev.kind != KIND || ev.pubkey != bunkerKey.lowercase() || !ev.signatureHolds) return null
        if (ev.tags.none { it.size >= 2 && it[0] == "p" && it[1].lowercase() == mine }) return null
        val from = runCatching { bunkerKey.unhex() }.getOrNull() ?: return null
        val plain = if (ev.content.contains("?iv=")) nip04Decrypt(ev.content, clientSecret, from)
        else Nip44.conversationKey(clientSecret, from)?.let { ck -> runCatching { Nip44.decrypt(ev.content, ck) }.getOrNull() }
        val d = MiniJson.obj(plain ?: return null) ?: return null
        val id = d["id"] as? String ?: return null
        return Reply(id, d["result"] as? String, d["error"] as? String)
    }

    /** What a dropped request means for the owner. */
    fun dropText(reason: Int): String = when (reason) {
        1, 2 -> "Your KEY no longer knows this app. Remove it in Favilla (Settings > Connection), then sign in with Favilla again in the app."
        3 -> "Your KEY had this request already."
        4 -> "Your KEY took the request for an old one. Check the phone's clock."
        5 -> "Your KEY is limiting how fast this app may ask. Try again in a moment."
        7 -> "Your KEY is short of memory. Try again in a moment."
        else -> "Your KEY couldn't read the request."
    }

    /** Send one request with 0x3B and poll 0x3C until its reply comes or the time is up. A reply that is
     *  not this request's goes to `stray` (another client's, when the relay bunker is also running).
     *  onWaiting is called once the KEY has the request and has not answered at once: it may be asking. */
    suspend fun call(
        caller: suspend (Int, ByteArray) -> AppChannel.Answer,
        event: LinkEvent,
        id: String,
        open: (String) -> Reply?,
        deadlineMs: Long,
        onWaiting: () -> Unit = {},
        stray: (String) -> Unit = {},
        pollMs: Long = 400,
    ): Reply {
        val body = event.json.toByteArray(Charsets.UTF_8)
        if (body.size > 32_768) throw KeyFailure("That is too large for the KEY to take (32 KB at most).")
        fun left() = deadlineMs - System.currentTimeMillis()
        var quiet = 0
        var told = false
        var cmd = AppChannel.C_NIP46
        while (true) {
            val a = caller(cmd, if (cmd == AppChannel.C_NIP46) body else ByteArray(0))
            if (a.rsp == AppChannel.R_ERR) {
                val st = a.body.firstOrNull()?.toInt()?.and(0xFF) ?: 0xFF
                // Busy: an approval is on the KEY's screen, or 8 requests wait. The request was not taken.
                if (st == Bunker.S_BUSY && cmd == AppChannel.C_NIP46 && left() > 1500) { if (!told) { told = true; onWaiting() }; delay(700); continue }
                throw KeyFailure(Bunker.refusal(st))
            }
            val r = (if (a.rsp == AppChannel.R_NIP46) Bunker.decodeReplies(a.body) else null) ?: throw KeyFailure("The KEY's answer couldn't be read.")
            r.drops.firstOrNull { it.id == event.id.take(16) }?.let { throw KeyFailure(dropText(it.reason)) }
            for (m in r.messages) {
                val reply = open(m)
                if (reply != null && reply.id == id) return reply
                if (reply == null) stray(m)
            }
            cmd = AppChannel.C_NIP46_POLL
            // The KEY says nothing more is coming and gave no reply: it ignored the request (a connect
            // with no live secret gets no answer, by design). Look three more times, then say so.
            if (r.more) quiet = 0 else if (++quiet > 3) throw KeyFailure("Your KEY gave no answer. If it asked on its screen, nobody pressed in time.")
            if (left() <= pollMs) throw KeyFailure("Your KEY did not answer in time.")
            if (!told) { told = true; onWaiting() }
            delay(pollMs)
        }
    }

    /** What an app asks to have signed, read from its JSON. Whatever id, pubkey and sig it carries are
     *  not trusted and not used; `pubkey` is kept only so a request for somebody else can be refused. */
    data class Unsigned(val kind: Int, val createdAt: Int, val tags: List<List<String>>, val content: String, val pubkey: String?) {
        /** As the KEY takes it (NIP-46 sign_event's one parameter). */
        fun json(owner: String): String =
            "{\"kind\":" + kind + ",\"content\":" + LinkEvent.quote(content) + ",\"tags\":" + LinkEvent.tagsJSON(tags) + ",\"created_at\":" + createdAt + ",\"pubkey\":" + LinkEvent.quote(owner) + "}"
    }

    fun unsigned(json: String): Unsigned? {
        val d = MiniJson.obj(json) ?: return null
        val kind = (d["kind"] as? Double)?.takeIf { it >= 0 && it <= 65535 && it == Math.floor(it) }?.toInt() ?: return null
        val at = (d["created_at"] as? Double)?.takeIf { it >= 0 && it <= Int.MAX_VALUE && it == Math.floor(it) }?.toInt() ?: return null
        val content = d["content"] as? String ?: return null
        val tags = (d["tags"] as? List<*> ?: emptyList<Any?>()).map { row -> (row as? List<*> ?: return null).map { it as? String ?: return null } }
        return Unsigned(kind, at, tags, content, (d["pubkey"] as? String)?.lowercase()?.takeIf { it.isNotEmpty() })
    }

    /** The KEY's answer to sign_event, checked: it must be the owner's signature over exactly the event
     *  that was asked for. The id is worked out here from what was asked, never taken from the answer, so
     *  a signature over anything else does not pass. Returns the signed event, built from what was asked. */
    fun signed(asked: Unsigned, result: String, owner: String): LinkEvent? {
        val got = LinkEvent.fromJson(result) ?: return null
        val sig = got.sig?.lowercase() ?: return null
        if (got.pubkey != owner.lowercase()) return null
        val ev = LinkEvent.rumor(owner.lowercase(), asked.createdAt, asked.kind, asked.tags, asked.content)
        if (got.id != ev.id) return null
        ev.sig = sig
        return if (ev.signatureHolds) ev else null
    }
}

// MARK: - Many requests at once: one poller, each reply to the request it answers

/** The KEY cannot take this now: out of reach, locked, or in another mode. Told apart from a refusal of
 *  one request, so the phone can stop asking for a short while. */
class KeyAway(text: String) : KeyFailure(text)

/** Several NIP-46 requests in flight over one link (the content providers, firmware issue #181): each is
 *  sent with 0x3B, one poller asks 0x3C while any waits, and every reply goes to the request whose id it
 *  carries. A reply for nobody here (another client's, when the relay bunker runs too) goes to `stray`. */
class Nip46Bus(
    private val caller: suspend (Int, ByteArray) -> AppChannel.Answer,
    private val scope: kotlinx.coroutines.CoroutineScope,
    private val stray: (String) -> Unit = {},
    private val pollMs: Long = 300,
) {
    private class Waiter(val secret: ByteArray, val bunkerKey: String, val eventId: String, val done: kotlinx.coroutines.CompletableDeferred<Nip46Client.Reply>)
    private val waiters = java.util.concurrent.ConcurrentHashMap<String, Waiter>()
    private val lock = Any()
    private var poller: kotlinx.coroutines.Job? = null
    val waiting: Int get() = waiters.size

    private fun refusal(st: Int): KeyFailure = if (st == 0x04 || st == 0x05) KeyAway(Bunker.refusal(st)) else KeyFailure(Bunker.refusal(st))

    /** Replies and drops out of a 0xB9 answer. */
    private fun take(a: AppChannel.Answer, poll: Boolean = false) {
        if (a.rsp == AppChannel.R_ERR) {
            val st = a.body.firstOrNull()?.toInt()?.and(0xFF) ?: 0xFF
            if (poll && st == Bunker.S_BUSY) return            // busy with an approval: ask again shortly
            throw refusal(st)
        }
        val r = (if (a.rsp == AppChannel.R_NIP46) Bunker.decodeReplies(a.body) else null) ?: throw KeyFailure("The KEY's answer couldn't be read.")
        for (d in r.drops) waiters.values.firstOrNull { it.eventId.startsWith(d.id) }?.done?.completeExceptionally(KeyFailure(Nip46Client.dropText(d.reason)))
        for (m in r.messages) route(m)
    }

    private fun route(m: String) {
        for (w in waiters.values.toList()) {
            val reply = Nip46Client.open(m, w.secret, w.bunkerKey) ?: continue
            waiters[reply.id]?.done?.complete(reply)        // a late reply to a request no longer waited for is let go
            return
        }
        stray(m)
    }

    private fun ensurePoller() = synchronized(lock) {
        if (poller?.isActive == true) return@synchronized
        poller = scope.launch {
            while (true) {
                delay(pollMs)
                synchronized(lock) { if (waiters.isEmpty()) { poller = null; return@launch } }
                try { take(caller(AppChannel.C_NIP46_POLL, ByteArray(0)), poll = true) }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (e: Exception) {
                    // The link or the KEY is gone for every request alike.
                    val why = e as? KeyFailure ?: KeyFailure("The KEY couldn't be reached.")
                    for (w in waiters.values.toList()) w.done.completeExceptionally(why)
                }
            }
        }
    }

    /** One request and its reply. Throws KeyAway when the KEY cannot take anything now, KeyFailure when
     *  this request was dropped or not answered within `timeoutMs`. */
    suspend fun call(secret: ByteArray, bunkerKey: String, id: String, method: String, params: List<String>, now: Int, nonce: ByteArray, aux: ByteArray, timeoutMs: Long): Nip46Client.Reply {
        val ev = Nip46Client.request(secret, bunkerKey, id, method, params, now, nonce, aux) ?: throw KeyFailure("The request couldn't be made.")
        val body = ev.json.toByteArray(Charsets.UTF_8)
        if (body.size > 32_768) throw KeyFailure("That is too large for the KEY to take (32 KB at most).")
        val w = Waiter(secret, bunkerKey, ev.id, kotlinx.coroutines.CompletableDeferred())
        waiters[id] = w
        try {
            val end = System.currentTimeMillis() + timeoutMs
            while (true) {
                val a = caller(AppChannel.C_NIP46, body)
                val st = if (a.rsp == AppChannel.R_ERR) a.body.firstOrNull()?.toInt()?.and(0xFF) else null
                // Busy: an approval is on the KEY's screen, or 8 requests wait. Not taken: send it again.
                if (st == Bunker.S_BUSY && System.currentTimeMillis() + 1500 < end) { delay(700); continue }
                take(a)
                break
            }
            ensurePoller()
            val left = end - System.currentTimeMillis()
            return kotlinx.coroutines.withTimeoutOrNull(maxOf(left, 1)) { w.done.await() } ?: throw KeyFailure("Your KEY did not answer in time.")
        } finally { waiters.remove(id) }
    }
}

// MARK: - One signature at a time, and what to tell an app that asked in the background

/** The KEY signs one event at a time (about 1.4 s each). When an app comes up, many relays ask at once:
 *  the phone gives the KEY one at a time, what a person did ahead of what the app signs by itself, and
 *  the time allowed for the KEY to answer is counted from a request's own turn, never from when it joined
 *  the queue (firmware issue #181, the review of run 140: counted from the call, the fourth relay in the
 *  queue timed out by waiting and opened a page). */
class SignTurns(private val scope: kotlinx.coroutines.CoroutineScope, private val maxQuiet: Int = 10) {
    class Job<T>(val quiet: Boolean, val started: kotlinx.coroutines.CompletableDeferred<Unit>, val result: kotlinx.coroutines.Deferred<T>)

    /** What the background way in tells the app. */
    sealed class Answer<out T> {
        /** The KEY answered, or failed, in time. */
        class Done<T>(val result: Result<T>) : Answer<T>()
        /** The KEY has had it for a while and is asking on its screen: the app may open the sheet (null). */
        object Asking : Answer<Nothing>()
        /** No page for this one: `rejected`. */
        object Refuse : Answer<Nothing>()
    }

    private val lock = Any()
    private var busy = false
    private val byHand = ArrayDeque<kotlinx.coroutines.CompletableDeferred<Unit>>()
    private val bySelf = ArrayDeque<kotlinx.coroutines.CompletableDeferred<Unit>>()
    private var quietOpen = 0
    /** Requests an app made by itself that are waiting or with the KEY. */
    val quietWaiting: Int get() = synchronized(lock) { quietOpen }

    private suspend fun turn(quiet: Boolean) {
        val go = synchronized(lock) {
            if (!busy) { busy = true; null } else kotlinx.coroutines.CompletableDeferred<Unit>().also { (if (quiet) bySelf else byHand).addLast(it) }
        }
        go?.await()
    }
    private fun release() = synchronized(lock) {
        val next = byHand.removeFirstOrNull() ?: bySelf.removeFirstOrNull()
        if (next == null) busy = false else next.complete(Unit)
    }

    /** Queue one signature. Null: it is one an app made by itself and `maxQuiet` of those are already
     *  waiting, so it is refused at once (a relay asks again later) instead of holding the app's thread. */
    fun <T> start(quiet: Boolean, work: suspend () -> T): Job<T>? {
        synchronized(lock) { if (quiet) { if (quietOpen >= maxQuiet) return null; quietOpen++ } }
        val started = kotlinx.coroutines.CompletableDeferred<Unit>()
        val result = scope.async {
            turn(quiet)
            started.complete(Unit)
            try { work() } finally { release(); if (quiet) synchronized(lock) { quietOpen-- } }
        }
        return Job(quiet, started, result)
    }

    /** Wait for a job's turn (at most `queueMs`), then for the KEY (at most `askingMs`, counted from the
     *  turn). What an app signs by itself never gets Asking: a page for a relay sign-in is never right. */
    suspend fun <T> answer(job: Job<T>, askingMs: Long = 5000, queueMs: Long = 40_000): Answer<T> {
        kotlinx.coroutines.withTimeoutOrNull(queueMs) { job.started.await() } ?: return if (job.quiet) Answer.Refuse else Answer.Asking
        val r = kotlinx.coroutines.withTimeoutOrNull(askingMs) { runCatching { job.result.await() } } ?: return if (job.quiet) Answer.Refuse else Answer.Asking
        return Answer.Done(r)
    }
}

// MARK: - NIP-55: which app, what it asks, and whether to go on

/** An app the owner allowed. Known by package and signing certificate: a changed certificate is another app. */
data class SignerApp(
    val pkg: String,
    /** SHA-256 of the app's signing certificate, hex. */
    val cert: String,
    val name: String,
    /** The app's own NIP-46 client key: the secret half, hex. Sealed at rest by the phone (Store). */
    val clientSecret: String,
    val bunkerKey: String,
    /** The KEY's Nostr pubkey when the app was allowed, hex. */
    val owner: String,
    /** When it was allowed, seconds. */
    val added: Long,
) {
    val clientPub: String get() = runCatching { SchnorrEC.xonly(clientSecret.unhex())?.hex() }.getOrNull() ?: ""

    companion object {
        fun listJson(apps: List<SignerApp>): String = "{\"apps\":[" + apps.joinToString(",") { a ->
            "{\"pkg\":" + LinkEvent.quote(a.pkg) + ",\"cert\":" + LinkEvent.quote(a.cert) + ",\"name\":" + LinkEvent.quote(a.name) +
                ",\"client\":" + LinkEvent.quote(a.clientSecret) + ",\"bunker\":" + LinkEvent.quote(a.bunkerKey) + ",\"owner\":" + LinkEvent.quote(a.owner) + ",\"added\":" + a.added + "}"
        } + "]}"

        fun list(json: String): List<SignerApp> {
            val rows = MiniJson.obj(json)?.get("apps") as? List<*> ?: return emptyList()
            return rows.mapNotNull { r ->
                val d = r as? Map<*, *> ?: return@mapNotNull null
                fun s(k: String) = d[k] as? String
                val hex64 = Regex("^[0-9a-f]{64}$")
                val a = SignerApp(s("pkg") ?: return@mapNotNull null, s("cert") ?: return@mapNotNull null, s("name") ?: "", s("client") ?: return@mapNotNull null,
                    s("bunker") ?: return@mapNotNull null, s("owner") ?: return@mapNotNull null, (d["added"] as? Double)?.toLong() ?: 0)
                if (hex64.matches(a.cert) && hex64.matches(a.clientSecret) && hex64.matches(a.bunkerKey) && hex64.matches(a.owner) && a.clientPub.isNotEmpty()) a else null
            }
        }
    }
}

object Nip55 {
    const val GET_PUBLIC_KEY = "get_public_key"
    const val SIGN_EVENT = "sign_event"
    /** Named by the spec, not answered in this version: said plainly, never guessed at. */
    val later = setOf("nip04_encrypt", "nip04_decrypt", "nip44_encrypt", "nip44_decrypt", "decrypt_zap_event")

    /** Who asked, as Android says: the package and the SHA-256 of its signing certificate. */
    data class Caller(val pkg: String, val cert: String)

    /** One request as it arrived. payload: what followed "nostrsigner:". */
    data class Request(val type: String, val payload: String, val id: String?, val currentUser: String?, val permissions: String?)

    sealed class Verdict {
        /** Refused before anything is asked of the owner or the KEY. */
        data class Refuse(val why: String) : Verdict()
        /** A new app (or a known package with another certificate): the ALLOW sheet, then the KEY. */
        data class Pair(val caller: Caller, val changedCertificate: Boolean) : Verdict()
        /** get_public_key from an app already allowed: its key, no ask. */
        data class Known(val app: SignerApp) : Verdict()
        data class Sign(val app: SignerApp, val event: Nip46Client.Unsigned) : Verdict()
    }

    const val OFF = "Sign for other apps is off. Turn it on in Favilla: Settings > Connection."
    const val NO_CALLER = "Favilla can't tell which app asked, so it has refused. Ask from the app's own sign-in page."
    const val NOT_ALLOWED = "This app hasn't been allowed yet. In the app, choose to sign in with a signer app and pick Favilla."
    const val OTHER_USER = "The app asked for another Nostr account than your KEY's. Refused."
    const val NOT_YET = "Favilla doesn't do that for other apps yet. It signs in and signs events."
    const val BAD_EVENT = "The app's event couldn't be read."

    /** current_user is the owner's key: 64 hex or an npub, nothing else. */
    fun isOwner(currentUser: String, owner: String): Boolean {
        val c = currentUser.trim().lowercase()
        if (c == owner.lowercase()) return true
        val pub = runCatching { owner.unhex() }.getOrNull() ?: return false
        return c.startsWith("npub1") && c == VaultLink.npub(pub)
    }

    /** What to do with a request. `caller` is null when Android named no calling app (started without
     *  a result, or from a browser): refused in this version. */
    fun decide(req: Request, caller: Caller?, apps: List<SignerApp>, on: Boolean): Verdict {
        if (!on) return Verdict.Refuse(OFF)
        if (caller == null || caller.pkg.isEmpty() || caller.cert.length != 64) return Verdict.Refuse(NO_CALLER)
        val app = apps.firstOrNull { it.pkg == caller.pkg && it.cert == caller.cert }
        val samePackage = apps.any { it.pkg == caller.pkg }
        return when (req.type) {
            GET_PUBLIC_KEY -> if (app != null) Verdict.Known(app) else Verdict.Pair(caller, samePackage)
            SIGN_EVENT -> {
                if (app == null) return Verdict.Refuse(NOT_ALLOWED)
                // current_user must be the KEY's own key. An app that leaves it out is held to the same key
                // by the event's own pubkey, when it has one, and the answer is always the owner's signature.
                val cur = req.currentUser?.takeIf { it.isNotBlank() }
                if (cur != null && !isOwner(cur, app.owner)) return Verdict.Refuse(OTHER_USER)
                val ev = Nip46Client.unsigned(req.payload) ?: return Verdict.Refuse(BAD_EVENT)
                if (ev.pubkey != null && ev.pubkey != app.owner) return Verdict.Refuse(OTHER_USER)
                Verdict.Sign(app, ev)
            }
            in later -> Verdict.Refuse(NOT_YET)
            else -> Verdict.Refuse(NOT_YET)
        }
    }

    /** The permissions an app sent with get_public_key, as lines to show. Shown only: nothing here is
     *  granted, and the KEY's own rules decide every request. */
    fun permissionLines(json: String?): List<String> {
        val text = json?.trim()?.takeIf { it.startsWith("[") } ?: return emptyList()
        val rows = MiniJson.obj("{\"p\":$text}")?.get("p") as? List<*> ?: return emptyList()
        val out = LinkedHashSet<String>()
        for (r in rows.take(40)) {
            val d = r as? Map<*, *> ?: continue
            val kind = (d["kind"] as? Double)?.toInt()
            out.add(when (d["type"] as? String) {
                SIGN_EVENT -> if (kind != null) "Sign events of kind $kind" else "Sign events"
                "nip04_encrypt", "nip44_encrypt" -> "Encrypt messages"
                "nip04_decrypt", "nip44_decrypt" -> "Read your messages"
                "decrypt_zap_event" -> "Read private zaps"
                GET_PUBLIC_KEY -> "See your public key"
                else -> continue
            })
        }
        return out.toList()
    }

    /** Kinds a person makes by doing something in the app (a note, a reply, a like, a repost, a follow, a
     *  profile, a delete, a zap, an article). Every other kind an app signs by itself, often and unasked
     *  (relay and server sign-ins, lists, drafts): when the KEY cannot be reached those are refused
     *  outright, so they do not each open a page. */
    val byHand = setOf(0, 1, 3, 5, 6, 7, 16, 1111, 9734, 30023)
    fun asksByItself(kind: Int): Boolean = kind !in byHand

    /** What a kind is, for the small sheet. Never the content. */
    fun kindName(kind: Int): String = when (kind) {
        0 -> "your profile"
        1 -> "a note"
        3 -> "your follow list"
        4, 14 -> "a message"
        5 -> "a delete request"
        6, 16 -> "a repost"
        7 -> "a reaction"
        1059, 13 -> "a wrapped message"
        9734 -> "a zap request"
        10002 -> "your relay list"
        22242 -> "a relay sign-in"
        24242, 27235 -> "a server sign-in"
        in 30000..39999 -> "a list or article (kind $kind)"
        else -> "an event of kind $kind"
    }

    /** One answer of a batch, as the `results` array carries it. */
    data class Answer(val pkg: String, val id: String?, val result: String, val event: String?)

    fun resultsJson(answers: List<Answer>): String = "[" + answers.joinToString(",") { a ->
        "{\"package\":" + LinkEvent.quote(a.pkg) + ",\"result\":" + LinkEvent.quote(a.result) + ",\"signature\":" + LinkEvent.quote(a.result) +
            ",\"id\":" + LinkEvent.quote(a.id ?: "") + (a.event?.let { ",\"event\":" + LinkEvent.quote(it) } ?: "") + "}"
    } + "]"
}
