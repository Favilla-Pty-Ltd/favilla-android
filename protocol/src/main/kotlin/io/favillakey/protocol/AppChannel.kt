// AppChannel.kt - the app channel to the KEY.
// Built against favilla-key-firmware docs/BLE_PASSKEY_PROTOCOL.md, "The app channel".
// The twin of the iPhone app's Shared/AppChannel.swift: keep the two in step.
//
// Every request carries a counter and a MAC, and answers that hold secrets come
// back encrypted. Wire: messages in 64-byte reports on 8F1A0005 (write) /
// 8F1A0006 (notify). Little-endian counter and report length.
// No Bluetooth here, so it is tested on its own (src/test).
package io.favillakey.protocol

/** The channel key and client id made at pairing. */
class Credentials(val key: ByteArray, val clientId: ByteArray) {
    init { require(key.size == 32 && clientId.size == 8) { "credentials size" } }
    override fun equals(other: Any?) = other is Credentials && key.contentEquals(other.key) && clientId.contentEquals(other.clientId)
    override fun hashCode() = clientId.contentHashCode()
    /** 40 bytes for the store: key then client id. */
    fun packed(): ByteArray = key + clientId
    companion object {
        fun unpack(d: ByteArray): Credentials? = if (d.size == 40) Credentials(d.copyOfRange(0, 32), d.copyOfRange(32, 40)) else null
    }
}

object AppChannel {
    // Reports
    const val F_START = 0x10
    const val F_CONT = 0x11
    const val MSG_MAX = 1088
    const val MSG_MAX_API = 40_960

    // Requests
    const val PAIR_COMMIT = 0x20
    const val PAIR_REVEAL = 0x22
    const val C_HELLO = 0x30
    const val C_FILL = 0x34
    const val C_CTAP = 0x35
    const val C_CANCEL = 0x36
    const val C_LIST = 0x37
    const val C_OTP = 0x38
    const val C_TIME = 0x39
    const val C_API = 0x3A
    const val C_NIP46 = 0x3B
    const val C_NIP46_POLL = 0x3C
    const val C_BUNKER_INFO = 0x3D
    const val C_NUDGE_SET = 0x3E
    const val C_VAULT_INFO = 0x3F
    const val C_VAULT_GET = 0x40
    const val C_VAULT_DONE = 0x41
    const val C_VAULT_PUT = 0x42
    const val C_SHOW = 0x43         // [id 8] -> rAck [status]: the entry's PASSWORD screen on the KEY
    const val C_HEALTH = 0x44
    const val C_ASSESS = 0x46
    const val C_PW_SAVE = 0x47      // ENCRYPTED [id 8][sLen][site][uLen][user][pLen][pass][nLen][note][flags?]
    const val C_PW_DELETE = 0x48    // [n][id 8 x n], n 1..20
    const val C_PW_RESULT = 0x49    // none -> rAck [state][id 8][reason][deleted u16 LE]
    const val C_ASSESS_ONE = 0x4A   // [id 8] -> rAck, ENCRYPTED
    const val C_IMPORT_BEGIN = 0x4B
    const val C_IMPORT_ITEM = 0x4C
    const val C_IMPORT_STATUS = 0x4D
    const val C_IMPORT_END = 0x4E
    const val C_GEN_PW = 0x4F
    const val C_TYPE_LOGIN = 0x51
    const val C_LIST_STATE = 0x52
    const val C_FIND = 0x53
    const val C_LIST_ANSWER = 0x54
    const val C_DUP_COUNT = 0x55
    const val C_DUP_TIDY = 0x56
    const val C_DUP_GROUPS = 0x57
    const val C_PW_ALSO = 0x58      // ENCRYPTED [op][id 8][wLen][website]
    const val C_PW_MERGE = 0x59     // [id keep 8][id other 8]
    const val C_PW_PUT_BACK = 0x60  // [id 8] of the old copy (KEY 11jk, firmware issue #184)

    // Answers
    const val R_PAIR_KEY = 0xA0
    const val R_PAIR_DONE = 0xA1
    const val R_HELLO = 0xB0
    const val R_ACK = 0xB1
    const val R_LOGIN = 0xB3
    const val R_CTAP = 0xB4
    const val R_KEEPALIVE = 0xB5
    const val R_LIST = 0xB6
    const val R_OTP = 0xB7
    const val R_API = 0xB8
    const val R_NIP46 = 0xB9
    const val R_BUNKER_INFO = 0xBA
    const val R_NUDGE = 0xBB
    const val R_VAULT_INFO = 0xBC
    const val R_VAULT_GET = 0xBD
    const val R_VAULT_PUT = 0xBE
    const val R_ERR = 0xBF
    const val R_HEALTH = 0xC0
    const val R_GEN_PW = 0xC1
    const val R_FIND = 0xC2
    const val R_LIST_STATE = 0xC3
    const val R_LIST_ANSWER = 0xC4
    const val R_DUP_COUNT = 0xC5
    const val R_DUP_GROUPS = 0xC6

    /** Answers whose body is encrypted. */
    val encrypted = setOf(R_LOGIN, R_CTAP, R_LIST, R_OTP, R_API, R_HEALTH, R_GEN_PW, R_FIND, R_LIST_STATE, R_LIST_ANSWER, R_DUP_COUNT, R_DUP_GROUPS, SealedFolder.R_RESULT, SignerMint.R_RESULT, SignIn.R_SCANNED)
    /** Requests whose body crosses encrypted, the command byte in the answer byte's place. */
    val encryptedRequests = setOf(C_PW_SAVE, C_IMPORT_ITEM, C_PW_ALSO, SignIn.C_ACCEPT)
    /** Requests whose 0xB1 answer comes back encrypted. */
    val encryptedAcks = setOf(C_ASSESS_ONE)

    // ---- Reports

    /** One message as 64-byte reports: [0x10][len lo][len hi][61] then [0x11][i][62], zero padded.
     *  The index counts up from 1 and wraps from 255 to 0. */
    fun reports(msg: ByteArray, limit: Int = MSG_MAX): List<ByteArray> {
        require(msg.isNotEmpty() && msg.size <= minOf(limit, 0xFFFF)) { "message size" }
        val out = ArrayList<ByteArray>()
        val r = ByteArray(64)
        r[0] = F_START.toByte(); r[1] = (msg.size and 0xFF).toByte(); r[2] = (msg.size shr 8).toByte()
        val n = minOf(61, msg.size)
        System.arraycopy(msg, 0, r, 3, n)
        out.add(r)
        var off = n
        var i = 1
        while (off < msg.size) {
            val c = ByteArray(64)
            c[0] = F_CONT.toByte(); c[1] = i.toByte()
            val k = minOf(62, msg.size - off)
            System.arraycopy(msg, off, c, 2, k)
            out.add(c)
            off += k
            i = (i + 1) and 0xFF
        }
        return out
    }

    /** Whole reports put together into writes of up to `perWrite` reports each. */
    fun writes(msg: ByteArray, perWrite: Int, limit: Int = MSG_MAX): List<ByteArray> =
        reports(msg, limit).chunked(maxOf(1, perWrite)).map { part -> part.reduce { a, b -> a + b } }

    class ReassemblyFailure(val why: String) : Exception(why)

    /** Reassembles reports (a notification may carry several) into whole messages. */
    class Reassembler(private val limit: Int = MSG_MAX) {
        private var want = 0
        private var buf = ByteArray(0)
        private var next = 0

        /** Feed one notification value; returns the messages it completes. */
        fun feed(value: ByteArray): List<ByteArray> {
            val done = ArrayList<ByteArray>()
            var off = 0
            while (off < value.size) {
                val r = value.copyOfRange(off, minOf(off + 64, value.size))
                off += 64
                val h = r.u8(0)
                if (h == F_START) {
                    if (r.size < 3) throw ReassemblyFailure("length")
                    val len = r.u8(1) or (r.u8(2) shl 8)
                    if (len <= 0 || len > limit) { reset(); throw ReassemblyFailure("length") }
                    want = len
                    buf = r.copyOfRange(3, minOf(r.size, 3 + minOf(61, len)))
                    next = 1
                } else if (h == F_CONT) {
                    if (want <= 0 || r.size < 2 || r.u8(1) != next) { reset(); throw ReassemblyFailure("order") }
                    buf += r.copyOfRange(2, minOf(r.size, 2 + (want - buf.size)))
                    next = (next + 1) and 0xFF
                } else continue
                if (want > 0 && buf.size >= want) { done.add(buf); reset() }
            }
            return done
        }

        fun reset() { want = 0; buf = ByteArray(0); next = 0 }
    }

    // ---- MACs and the keystream

    /** [cmd][clientId 8][ctr 4 LE][body][mac16], mac16 = H(K, "REQ" || everything before it)[0..15]. */
    fun request(cmd: Int, creds: Credentials, ctr: Long, body: ByteArray = ByteArray(0)): ByteArray {
        var m = bytesOf(cmd) + creds.clientId + le32(ctr)
        m += if (cmd in encryptedRequests) keystream(body, cmd, ctr, creds) else body
        return m + hmac(creds.key, "REQ".toByteArray() + m).copyOf(16)
    }

    /** XOR with the keystream: Ke = H(K, "FAVILLA-CHAN-ENC-1"),
     *  block i = H(Ke, rsp || clientId || ctr || index). The same call decrypts.
     *  The index is one byte for blocks 0 to 254; from block 255 it is 0xFF || i u16 LE. */
    fun keystream(body: ByteArray, rsp: Int, ctr: Long, creds: Credentials): ByteArray {
        val ke = hmac(creds.key, "FAVILLA-CHAN-ENC-1".toByteArray())
        val out = body.copyOf()
        var i = 0
        while (i < out.size) {
            val blk = i / 32
            val seed = bytesOf(rsp) + creds.clientId + le32(ctr) +
                (if (blk < 255) bytesOf(blk) else bytesOf(0xFF, blk and 0xFF, blk shr 8))
            val ks = hmac(ke, seed)
            for (j in 0 until minOf(32, out.size - i)) out[i + j] = (out[i + j].toInt() xor ks[j].toInt()).toByte()
            i += 32
        }
        return out
    }

    class Answer(val rsp: Int, val ctr: Long, val body: ByteArray)

    /** [0xBF][cmd][status], no mac: the KEY has no key for this phone (or a pre-key error). */
    class Unauthenticated(val cmd: Int, val status: Int) : Exception("refused 0x%02X: 0x%02X".format(cmd, status))
    class BadMac : Exception("bad mac")
    class WrongClient : Exception("wrong client")
    class Short : Exception("short message")

    /** Check an answer's mac and client, decrypt its body if it is an encrypted type. */
    fun open(m: ByteArray, creds: Credentials): Answer {
        if (m.size == 3 && m.u8(0) == R_ERR) throw Unauthenticated(m.u8(1), m.u8(2))
        if (m.size < 1 + 8 + 4 + 16) throw Short()
        val head = m.copyOfRange(0, m.size - 16)
        val tag = m.copyOfRange(m.size - 16, m.size)
        val want = hmac(creds.key, "RSP".toByteArray() + head).copyOf(16)
        if (!constantTimeEqual(want, tag)) throw BadMac()
        if (!m.copyOfRange(1, 9).contentEquals(creds.clientId)) throw WrongClient()
        val ctr = m.u8(9).toLong() or (m.u8(10).toLong() shl 8) or (m.u8(11).toLong() shl 16) or (m.u8(12).toLong() shl 24)
        var body = m.copyOfRange(13, m.size - 16)
        if (m.u8(0) in encrypted) body = keystream(body, m.u8(0), ctr, creds)
        return Answer(m.u8(0), ctr, body)
    }

    /** The 0xB1 answer to one of `encryptedAcks`, decrypted. Anything else is returned as it is. */
    fun unsealAck(a: Answer, cmd: Int, creds: Credentials): Answer =
        if (cmd in encryptedAcks && a.rsp == R_ACK) Answer(a.rsp, a.ctr, keystream(a.body, R_ACK, a.ctr, creds)) else a

    /** An authenticated replay refusal: 0xBF body [0x09][floor u32 LE]. */
    fun replayFloor(body: ByteArray): Long? {
        if (body.size < 5 || body.u8(0) != 0x09) return null
        return body.u8(1).toLong() or (body.u8(2).toLong() shl 8) or (body.u8(3).toLong() shl 16) or (body.u8(4).toLong() shl 24)
    }

    // ---- Request bodies

    /** TIME: [unix time 8, big endian]. */
    fun timeBody(unixSeconds: Long): ByteArray = be64(maxOf(0, unixSeconds))

    /** FILL and TYPE_LOGIN: [sLen][site][uLen][user]. */
    fun fillBody(site: String, user: String = ""): ByteArray {
        val s = site.toByteArray().let { if (it.size > 255) it.copyOf(255) else it }
        val u = user.toByteArray().let { if (it.size > 255) it.copyOf(255) else it }
        return bytesOf(s.size) + s + bytesOf(u.size) + u
    }

    /** OTP: [sLen][site][unix time 8, big endian]. */
    fun otpBody(site: String, unixSeconds: Long): ByteArray {
        val s = site.toByteArray()
        return bytesOf(s.size) + s + timeBody(unixSeconds)
    }

    /** LIST: [start hi][start lo]; with health a third byte, flags: 0x01 health,
     *  0x03 with dates (KEY 11hq), 0x07 with the other websites (KEY 11ht). */
    fun listBody(start: Int, health: Boolean = false, dated: Boolean = false, websites: Boolean = false): ByteArray {
        val head = bytesOf((start shr 8) and 0xFF, start and 0xFF)
        return if (health) head + bytesOf(if (websites) 0x07 else if (dated) 0x03 else 0x01) else head
    }

    /** FIND: [sLen][site]. */
    fun findBody(site: String): ByteArray { val s = site.toByteArray(); return bytesOf(s.size) + s }

    /** GEN_PW: [kind][minLen][maxLen][required][allowed][sLen][specials].
     *  The default: strong, 20 characters, every class, the KEY's own specials. */
    fun genPwBody(kind: Int = 0x01, minLen: Int = 20, maxLen: Int = 20, required: Int = 0x0F, allowed: Int = 0x0F, specials: String = ""): ByteArray {
        val s = specials.toByteArray(Charsets.US_ASCII)
        return bytesOf(kind, minLen, maxLen, required, allowed, s.size) + s
    }

    const val PW_SITE_MAX = 199
    const val PW_FIELD_MAX = 128
    const val PW_ALL_MAX = 415

    class PwFieldProblem(val text: String) : Exception(text)

    /** UTF-8 with no control characters (U+0000..U+001F, DEL, U+0080..U+009F). */
    fun pwTextOK(s: String): Boolean = s.none { it.code < 0x20 || it.code in 0x7F..0x9F }

    /** PW_SAVE body, before encryption. `id` null: a new entry (needs a password).
     *  An edit: empty `pass` keeps the password, empty `note` keeps the note.
     *  `flags` bit0 keeps the old password as "<site> (old)". */
    fun pwSaveBody(id: ByteArray?, site: String, user: String, pass: String, note: String = "", flags: Int? = null): ByteArray {
        val s = site.toByteArray(); val u = user.toByteArray(); val p = pass.toByteArray(); val n = note.toByteArray()
        if (s.isEmpty()) throw PwFieldProblem("The site can't be empty.")
        if (s.size > PW_SITE_MAX) throw PwFieldProblem("The site is too long for the KEY: 199 bytes at most.")
        for ((name, f) in listOf("username" to u, "password" to p, "note" to n))
            if (f.size > PW_FIELD_MAX) throw PwFieldProblem("The $name is too long for the KEY: 128 bytes at most.")
        if (s.size + u.size + p.size + n.size > PW_ALL_MAX)
            throw PwFieldProblem("Too long for the KEY: site, username, password and note come to 415 bytes at most together.")
        for ((name, f) in listOf("site" to site, "username" to user, "password" to pass, "note" to note))
            if (!pwTextOK(f)) throw PwFieldProblem("The $name has a character the KEY can't store (a line break or other control character).")
        if (id == null && p.isEmpty()) throw PwFieldProblem("A new entry needs a password.")
        var d = id ?: ByteArray(8)
        require(d.size == 8) { "id size" }
        for (f in listOf(s, u, p, n)) d = d + bytesOf(f.size) + f
        if (flags != null) d += bytesOf(flags)
        return d
    }

    /** PW_DELETE body: [n][id 8 x n], n 1..20. */
    fun pwDeleteBody(ids: List<ByteArray>): ByteArray? {
        if (ids.size !in 1..20 || ids.any { it.size != 8 }) return null
        return ids.fold(bytesOf(ids.size)) { a, b -> a + b }
    }

    /** PW_ALSO's body. null: not something the KEY takes (3..100 bytes, an 8-byte id). */
    fun pwAlsoBody(add: Boolean, id: ByteArray, website: String): ByteArray? {
        val w = website.trim().toByteArray()
        if (id.size != 8 || w.size !in 3..100) return null
        return bytesOf(if (add) 0x01 else 0x02) + id + bytesOf(w.size) + w
    }

    /** PW_PUT_BACK's body: the old copy's id. Not encrypted. */
    fun pwPutBackBody(old: ByteArray): ByteArray? = if (old.size == 8) old.copyOf() else null
    /** PW_PUT_BACK's 0xB1 status when it is not 0x00. 0x07: not an old copy, or a KEY before 11jk. */
    fun pwPutBackAck(st: Int): String = when (st) {
        0x03 -> "The KEY no longer has that old password. Read the list again."
        0x07 -> KeyMenu.OldCopy.NEEDS_UPDATE
        else -> pwStatusText(st)
    }

    fun pwMergeBody(keep: ByteArray, other: ByteArray): ByteArray? =
        if (keep.size != 8 || other.size != 8 || keep.contentEquals(other)) null else keep + other

    // ---- Answer bodies

    /** HELLO's answer: [status][life][drop name 8][pair id 8] (the pair id from KEY 11ah). */
    class Hello(val status: Int, val life: Int, val drop: String, val pairId: ByteArray?) {
        val isVault: Boolean get() = life == 1 || life == 2
        val isNostr: Boolean get() = life == 3
    }
    fun parseHello(b: ByteArray): Hello? {
        if (b.size < 2) return null
        val drop = if (b.size >= 10) String(b.copyOfRange(2, 10), Charsets.US_ASCII).trimEnd('\u0000', ' ') else ""
        return Hello(b.u8(0), b.u8(1), drop, if (b.size >= 18) b.copyOfRange(10, 18) else null)
    }

    /** What a life number means, in the words the app shows. */
    fun lifeName(l: Int?): String = when (l) {
        1 -> "VAULT mode (locked)"
        2 -> "VAULT mode"
        3 -> "NOSTR Bluetooth mode"
        4 -> "another mode"
        else -> "not known yet"
    }

    class Login(val user: String, val password: String)

    /** 0xB3 body: [0x00][uLen][user][pLen][password], or one status byte:
     *  0x02 cancelled or timed out, 0x03 no saved login, 0x05 locked. */
    fun parseFill(b: ByteArray): Login {
        if (b.isEmpty()) throw BodyMalformed()
        if (b.u8(0) != 0x00) throw BodyStatus(b.u8(0))
        val r = Reader(b, 1)
        val user = r.text(); val pass = r.text()
        if (!r.atEnd) throw BodyMalformed()
        return Login(user, pass)
    }

    fun fillStatusText(s: Int): String = when (s) {
        0x02 -> "Cancelled on the KEY, or nobody picked a login in time."
        0x03 -> "There's no saved login for this site on your KEY."
        0x05 -> "Your KEY is locked. Enter the VAULT PIN on the KEY, then try again."
        else -> "The KEY couldn't give the login (status 0x%02X).".format(s)
    }

    /** 0xB7 body: [0x00][n][n ASCII digits]. */
    fun parseOtp(b: ByteArray): String {
        if (b.isEmpty()) throw BodyMalformed()
        if (b.u8(0) != 0x00) throw BodyStatus(b.u8(0))
        if (b.size < 2 || b.u8(1) !in 4..10 || b.size != 2 + b.u8(1)) throw BodyMalformed()
        val d = b.copyOfRange(2, b.size)
        if (d.any { it < 0x30 || it > 0x39 }) throw BodyMalformed()
        return String(d, Charsets.US_ASCII)
    }

    /** 0xC1 body: [status][pLen][password]. */
    fun parseGenPw(b: ByteArray): String {
        if (b.isEmpty()) throw BodyMalformed()
        if (b.u8(0) != 0x00) throw BodyStatus(b.u8(0))
        val r = Reader(b, 1)
        val p = r.text()
        if (p.isEmpty() || !r.atEnd) throw BodyMalformed()
        return p
    }

    fun genPwStatusText(s: Int): String = when (s) {
        0x05 -> "Your KEY is locked. Enter the VAULT PIN on the KEY, then try again."
        0x06 -> "The KEY has made 10 passwords in a minute. Wait a moment, then try again."
        0x07 -> "The KEY couldn't make a password to this site's rules."
        0x0E -> "The KEY's random generator didn't answer. Try again."
        0x11 -> "The vault limit needs your PIN. Enter the VAULT PIN on the KEY, then try again."
        else -> statusText(s)
    }

    /** The KEY's health byte on a password entry. */
    class Health(val raw: Int) {
        val strength: Int get() = raw and 0x03            // 0 unknown, 1 weak, 2 fair, 3 strong
        val origin: Int get() = (raw shr 2) and 0x03      // 0 unknown, 1 made on this KEY, 2 the owner's own, 3 imported
        val reused: Boolean get() = raw and 0x10 != 0
        val breached: Boolean get() = raw and 0x20 != 0
        val checked: Boolean get() = raw and 0x40 != 0
        val hasCode: Boolean get() = raw and 0x80 != 0    // a one-time code is linked to this entry
    }

    class ListEntry(
        val passkey: Boolean,
        val site: String,
        val user: String,
        val credentialId: ByteArray? = null,
        val userHandle: ByteArray? = null,
        val health: Health? = null,
        val id: ByteArray? = null,          // what SHOW, PW_SAVE and PW_DELETE take
        val updated: Long = 0,              // Unix time of the last save; 0 when the KEY did not know
        val dated: Boolean = false,         // the row came with a date field (type 0x03 or 0x04)
        val websites: List<String>? = null, // type 0x04: the login's other websites; null when the KEY did not say
        val sited: Boolean = false,         // the row came with the websites field (type 0x04)
    )

    class ListPage(val total: Int, val entries: List<ListEntry>, val more: Boolean)

    /** 0xB6 body: [0x00][total hi][total lo][count] entries [more].
     *  Row types: 0x00 password [sLen][site][uLen][user]; 0x01 passkey
     *  ...[idLen][credential id][hLen][user handle]; 0x02 ...[health][id 8];
     *  0x03 ...[health][id 8][updated u32 LE]; 0x04 ...[aLen][websites]. */
    fun parseList(b: ByteArray): ListPage {
        if (b.isEmpty()) throw BodyMalformed()
        if (b.u8(0) != 0x00) throw BodyStatus(b.u8(0))
        if (b.size < 5) throw BodyMalformed()
        val total = (b.u8(1) shl 8) or b.u8(2)
        val count = b.u8(3)
        val r = Reader(b, 4)
        val out = ArrayList<ListEntry>()
        repeat(count) {
            val kind = r.byte()
            val site = r.text(); val user = r.text()
            when (kind) {
                0x00 -> out.add(ListEntry(false, site, user))
                0x02 -> { val h = r.byte(); out.add(ListEntry(false, site, user, health = Health(h), id = r.take(8))) }
                0x03 -> {
                    val h = r.byte(); val id = r.take(8)
                    out.add(ListEntry(false, site, user, health = Health(h), id = id, updated = r.u32le(), dated = true))
                }
                0x04 -> {
                    val h = r.byte(); val id = r.take(8); val t = r.u32le()
                    val n = r.byte()
                    val also = if (n == 0xFF) null else String(r.take(n), Charsets.UTF_8).split(' ').filter { it.isNotEmpty() }
                    out.add(ListEntry(false, site, user, health = Health(h), id = id, updated = t, dated = true, websites = also, sited = true))
                }
                0x01 -> {
                    val cred = r.take(r.byte())
                    val handle = r.take(r.byte())
                    out.add(ListEntry(true, site, user, credentialId = cred, userHandle = handle))
                }
                else -> throw BodyMalformed()
            }
        }
        val more = r.byte()
        if (!r.atEnd) throw BodyMalformed()
        return ListPage(total, out, more == 1)
    }

    class FindPage(val flags: Int, val hits: List<ListEntry>, val scores: List<Int>) {
        val loading: Boolean get() = flags and 0x01 != 0   // some names are still loading on the KEY
        val more: Boolean get() = flags and 0x02 != 0      // more matches than fit
    }

    /** 0xC2 body: [0x00][flags][count], then per entry
     *  [0x02][sLen][site][uLen][user][health][id 8][score] (3 exact, 2 same domain, 1 close name). */
    fun parseFind(b: ByteArray): FindPage {
        if (b.isEmpty()) throw BodyMalformed()
        if (b.u8(0) != 0x00) throw BodyStatus(b.u8(0))
        if (b.size < 3) throw BodyMalformed()
        val r = Reader(b, 3)
        val hits = ArrayList<ListEntry>(); val scores = ArrayList<Int>()
        repeat(b.u8(2)) {
            if (r.byte() != 0x02) throw BodyMalformed()
            val site = r.text(); val user = r.text()
            val h = r.byte(); val id = r.take(8)
            scores.add(r.byte())
            hits.add(ListEntry(false, site, user, health = Health(h), id = id))
        }
        return FindPage(b.u8(1), hits, scores)
    }

    /** 0xC3 body: [status][state 16]. The state changes whenever the list does. */
    fun parseListState(b: ByteArray): ByteArray {
        if (b.isEmpty()) throw BodyMalformed()
        if (b.u8(0) != 0x00) throw BodyStatus(b.u8(0))
        if (b.size != 17) throw BodyMalformed()
        return b.copyOfRange(1, 17)
    }

    /** PW_RESULT: state 0 asking, 1 done, 2 declined, 3 timed out, 4 changed meanwhile, 5 failed, 6 no job. */
    class PwResult(val state: Int, val id: ByteArray, val reason: Int, val deleted: Int)
    fun parsePwResult(b: ByteArray): PwResult? {
        if (b.size < 10) return null
        return PwResult(b.u8(0), b.copyOfRange(1, 9), b.u8(9), if (b.size >= 12) b.u8(10) or (b.u8(11) shl 8) else 0)
    }

    /** What the KEY counts: copies a tidy would delete, groups with the same site and
     *  username but different passwords (never touched), and logins it has not read
     *  since the unlock and so could not compare. */
    class DupCount(val extras: Int, val choices: Int, val unknown: Int)
    fun parseDupCount(b: ByteArray): DupCount {
        if (b.isEmpty()) throw BodyMalformed()
        if (b.u8(0) != 0x00) throw BodyStatus(b.u8(0))
        if (b.size < 7) throw BodyMalformed()
        fun u16(i: Int) = b.u8(i) or (b.u8(i + 1) shl 8)
        return DupCount(u16(1), u16(3), u16(5))
    }

    fun dupTidyAck(st: Int): String = when (st) {
        0x03 -> "Nothing to tidy: the KEY found no extra copies."
        0x05 -> "Your KEY is locked. Enter the VAULT PIN on it."
        0x06 -> "The KEY is busy with another job. Try again in a moment."
        0x04 -> "The KEY isn't in VAULT mode."
        else -> "The KEY refused (0x%02X). Tidying needs KEY firmware 11hl or later.".format(st)
    }

    /** 0xC0 body: [status][pending u16 LE][count][prefix 3 x count]; a prefix is
     *  5 hex digits packed high nibble first, the last nibble 0. */
    class HealthPage(val pending: Int, val prefixes: List<String>)
    fun parseHealth(b: ByteArray): HealthPage {
        if (b.isEmpty()) throw BodyMalformed()
        if (b.u8(0) != 0x00) throw BodyStatus(b.u8(0))
        if (b.size < 4 || b.size != 4 + 3 * b.u8(3)) throw BodyMalformed()
        val out = (0 until b.u8(3)).map { k -> b.copyOfRange(4 + 3 * k, 7 + 3 * k).hex().uppercase().dropLast(1) }
        return HealthPage(b.u8(1) or (b.u8(2) shl 8), out)
    }

    // ---- Breach check (HEALTH, k-anonymity against Have I Been Pwned)

    /** A bucket over HEALTH_PART suffixes goes in parts, bit 15 of n (more) set
     *  on all but the last (issue #32). A bucket under HEALTH_MIN is never sent,
     *  so the KEY never records "clean" from a short or failed fetch (#73). */
    const val HEALTH_PART = 1000
    const val HEALTH_MIN = 100
    const val hibpUnreached = "Couldn't reach Have I Been Pwned, nothing was checked."

    /** Keep the suffixes seen at least once; count 0 lines are Add-Padding. */
    fun parseHibp(text: String): Pair<List<String>, Int> {
        val lines = text.split('\n', '\r').filter { it.isNotBlank() }
        val kept = lines.mapNotNull { line ->
            val parts = line.split(':')
            if (parts.size != 2) return@mapNotNull null
            val n = parts[1].trim().toIntOrNull() ?: return@mapNotNull null
            if (n <= 0) return@mapNotNull null
            val sfx = parts[0].trim().uppercase()
            if (sfx.length == 35 && sfx.all { it in '0'..'9' || it in 'A'..'F' }) sfx else null
        }
        return kept to lines.size
    }

    /** The HEALTH bodies for one whole bucket, in parts of HEALTH_PART. null for
     *  a bucket under HEALTH_MIN suffixes, or one that will not pack. */
    fun healthParts(prefix: String, suffixes: List<String>, short: Boolean = false): List<ByteArray>? {
        if (suffixes.size < HEALTH_MIN) return null
        val out = ArrayList<ByteArray>(); var sent = 0
        while (sent < suffixes.size) {
            val end = minOf(sent + HEALTH_PART, suffixes.size)
            val body = healthBody(prefix, suffixes.subList(sent, end), end < suffixes.size, short) ?: return null
            out.add(body); sent = end
        }
        return out
    }

    /** `short` (KEY 11il, firmware issue #143): each line is only its first 5
     *  bytes (10 of the 35 hex digits), bit 14 of n set on every part. */
    fun healthBody(prefix: String, suffixes: List<String>, more: Boolean = false, short: Boolean = false): ByteArray? {
        if (prefix.length != 5 || suffixes.size > HEALTH_PART) return null
        val p = packHex(prefix + "0") ?: return null
        val out = java.io.ByteArrayOutputStream(p.size + 2 + suffixes.size * (if (short) 5 else 18))
        out.write(p)
        val n = suffixes.size or (if (more) 0x8000 else 0) or (if (short) 0x4000 else 0)
        out.write(n and 0xFF); out.write(n shr 8)
        for (s in suffixes) {
            if (s.length != 35) return null
            val x = packHex(s + "0") ?: return null
            if (short) out.write(x, 0, 5) else out.write(x)
        }
        return out.toByteArray()
    }

    /** After the KEY's answer to the FIRST part of a bucket sent short: 0x07
     *  there means a KEY before 11il (the app never sends under HEALTH_MIN
     *  lines, so it is not "too small"): send the bucket again in the long
     *  form and keep to it for the session. */
    fun healthFallsBack(short: Boolean, part: Int, refused07: Boolean): Boolean = short && part == 0 && refused07

    /** How many buckets are fetched ahead of the one being sent (issue #143). */
    const val HEALTH_AHEAD = 4

    /** Pack an even-length hex string, high nibble first. null on a bad digit. */
    fun packHex(s: String): ByteArray? {
        val c = s.uppercase()
        if (c.length % 2 != 0) return null
        val out = ByteArray(c.length / 2)
        var i = 0
        while (i < c.length) {
            val h = hexVal(c[i]); val l = hexVal(c[i + 1])
            if (h < 0 || l < 0) return null
            out[i / 2] = ((h shl 4) or l).toByte(); i += 2
        }
        return out
    }
    private fun hexVal(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'; in 'A'..'F' -> c - 'A' + 10; else -> -1
    }

    // ---- Voice sign-in (TYPE_LOGIN, KEY 11gk, issue #90)

    /** "log into Forge PC" -> "Forge PC": the leading words off, then "the" or
     *  "my", the dots out of spoken letters ("P.C." -> "PC"), printable ASCII,
     *  at most 100 bytes. null when nothing is left. */
    fun spokenName(heard: String): String? {
        var s = heard.replace('’', '\'').replace('‘', '\'')
        s = s.filter { it.code in 0x20..0x7E }
        fun tidy(t: String) = t.split(' ').filter { it.isNotEmpty() }.joinToString(" ")
        s = tidy(s)
        fun strip(words: List<String>) {
            val low = s.lowercase()
            for (w in words) if (low == w || low.startsWith("$w ")) { s = tidy(s.drop(w.length)); return }
        }
        strip(listOf("log into", "log in to", "login to", "sign into", "sign in to", "open"))
        strip(listOf("the", "my"))
        s = Regex("(?<![A-Za-z0-9])([A-Za-z])\\.").replace(s) { it.groupValues[1] }
        while (s.isNotEmpty() && s.last() in ".,!?;:") s = s.dropLast(1)
        s = tidy(s)
        while (s.toByteArray().size > 100) s = s.dropLast(1)
        s = tidy(s)
        return if (s.isEmpty()) null else s
    }

    /** TYPE_LOGIN's status at once, when it is not "on the KEY". */
    fun typeLoginAck(st: Int): String = when (st) {
        0x04 -> "Your KEY isn't in VAULT mode. Restart it and choose VAULT."
        0x05 -> "Enter the VAULT PIN on the KEY first."
        else -> statusText(st)
    }

    /** TYPE_LOGIN's outcome (the R_LOGIN byte). */
    fun typeLoginText(st: Int, name: String): String = when (st) {
        0x01 -> "Typed on the computer."
        0x02 -> "Cancelled on the KEY."
        0x03 -> "No saved login called $name."
        0x05 -> "Enter the VAULT PIN on the KEY first."
        0x18 -> "Plug the KEY into the computer by USB, then try again."
        else -> "The KEY answered with a status this app doesn't know (0x%02X).".format(st)
    }

    /** VAULT_INFO's answer (0xBC): [status][vault pub 32][last backup unix u32 LE]
     *  [records in it u16 LE][dirty 1][asked bits 1][relay host]. */
    class VaultInfo(val status: Int, val pubkey: ByteArray = ByteArray(0), val lastBackup: Long = 0, val records: Int = 0,
                    val dirty: Boolean = false, val asked: Int = 0, val relay: String = "")
    fun parseVaultInfo(b: ByteArray): VaultInfo? {
        if (b.isEmpty()) return null
        if (b.u8(0) != 0x00) return VaultInfo(b.u8(0))
        if (b.size < 41) return null
        val r = Reader(b, 1)
        val pub = r.take(32); val at = r.u32le(); val n = r.u16le(); val dirty = r.byte(); val asked = r.byte()
        return VaultInfo(0, pub, at, n, dirty != 0, asked, String(b.copyOfRange(r.pos, b.size), Charsets.US_ASCII))
    }

    // ---- Words for the KEY's statuses (the same sentences as the iPhone app, with "phone" for "iPhone")

    fun pwAlsoAck(st: Int, add: Boolean): String = when (st) {
        0x07 -> "Not a website. Type an address like my.example.com."
        0x03 -> "That login or website isn't on the KEY any more. Read the list again."
        0x17 -> "Already covered: this login already takes every address of that site."
        0x12 -> "No room: a login holds up to 8 websites."
        else -> pwStatusText(st)
    }

    /** S_EXISTS (0x17) in full: a website covers its whole registrable domain, so the one already there takes the new address too. */
    fun pwAlsoCovered(by: String?, domain: String): String =
        if (by.isNullOrEmpty()) "Already covered: this login already takes every $domain address."
        else "Already covered: $by covers every $domain address."

    fun pwMergeAck(st: Int): String = when (st) {
        0x19 -> "These two have different usernames, so the KEY keeps them as two accounts."
        0x03 -> "The KEY no longer has one of these logins. Read the list again."
        0x07 -> "The KEY can't join these two (an old copy, or the same login twice)."
        else -> pwStatusText(st)
    }

    fun pwFailedText(reason: Int): String =
        if (reason == 0x11) "The vault limit needs your PIN. Lock and unlock the KEY, then save again." else pwStatusText(reason)

    fun pwStatusText(s: Int): String = when (s) {
        0x03 -> "The KEY has no entry with that id any more. The list has been read again."
        0x04 -> "Your KEY is in NOSTR mode. Editing accounts needs its VAULT side: on the KEY choose VAULT, enter the VAULT PIN, and leave it on its home screen."
        0x05 -> "Your KEY is locked. Enter the VAULT PIN on the KEY, then try again."
        0x06 -> "The KEY is already asking about another entry. Answer it on the KEY first."
        0x10 -> "The KEY is full, passkeys and passwords together."
        0x11 -> "The KEY has used its record opens for this sitting. Lock and unlock the KEY, then try again."
        0x12 -> "Too long for the KEY: site, username, password and note come to 415 bytes at most together."
        0x0E -> "The KEY couldn't write the entry. Try again."
        else -> statusText(s)
    }

    fun statusText(s: Int): String = when (s) {
        0x04 -> "Your KEY isn't in VAULT mode. Restart it and choose VAULT."
        0x05 -> "Your KEY is locked. Enter the VAULT PIN on the KEY, then try again."
        0x06 -> "Your KEY is busy with another request. Finish it on the KEY, then try again."
        0x07 -> "The KEY couldn't read the request."
        0x08 -> "This app isn't paired with the KEY any more. Pair it again in the Favilla app."
        0x0A -> "The KEY doesn't know this phone. On the KEY: ${KeyMenu.pairAPhone()}, then PAIR THE APP in Favilla."
        0x0B -> "Pairing was refused on the KEY."
        0x0C -> "The KEY already has 4 apps paired. On the KEY: ${KeyMenu.forgetPhones()}, then pair again."
        0x0E -> "The KEY couldn't save the pairing. Try again."
        else -> "The KEY refused the request (status 0x%02X).".format(s)
    }

    /** The code as the KEY shows it: "123 456". */
    fun spaced(code: String): String = if (code.length == 6) code.substring(0, 3) + " " + code.substring(3) else code
}
