// Ctap.kt - passkeys with the KEY: CTAP2 bodies, the FIDO Bluetooth framing on
// 8F1A0010-12, and what the phone's credential system needs back.
// Built against favilla-key-firmware docs/BLE_PASSKEY_PROTOCOL.md.
// The twin of the iPhone app's Shared/Ctap.swift.
package io.favillakey.protocol

import java.security.MessageDigest

object Ctap {
    // Commands (protocol doc, Framing)
    const val CMD_PING = 0x81
    const val CMD_KEEPALIVE = 0x82
    const val CMD_MSG = 0x83
    const val CMD_ANSWER = 0x84
    const val CMD_CANCEL = 0xBE
    const val CMD_ERROR = 0xBF
    const val MAX_BODY = 1024

    // ---- Framing (the raw FIDO path; a paired app sends CTAP through the app channel instead)

    /** Split one command into writes of at most `max` bytes:
     *  first [cmd][len hi][len lo][data...], then [seq][data...] with seq from 0. */
    fun frames(cmd: Int, payload: ByteArray, max: Int): List<ByteArray> {
        require(max >= 4) { "control point length too small" }
        val out = ArrayList<ByteArray>()
        val n0 = minOf(payload.size, max - 3)
        out.add(bytesOf(cmd, (payload.size shr 8) and 0xFF, payload.size and 0xFF) + payload.copyOfRange(0, n0))
        var off = n0
        var seq = 0
        while (off < payload.size) {
            val n = minOf(payload.size - off, max - 1)
            out.add(bytesOf(seq) + payload.copyOfRange(off, off + n))
            off += n
            seq = (seq + 1) and 0xFF
        }
        return out
    }

    sealed class Event {
        class Keepalive(val state: Int) : Event()     // 0x01 processing, 0x02 waiting for the user on the KEY
        class Message(val body: ByteArray) : Event()  // a whole MSG body: status byte + CBOR
        class Answer(val body: ByteArray) : Event()   // a whole password answer (0x84)
        class Ping(val body: ByteArray) : Event()
        class Error(val code: Int) : Event()          // the KEY's framing error code
    }

    class FramingFailure(val why: String) : Exception(why)

    /** Reassembles notifications into whole replies. */
    class Reassembler {
        private var cmd = 0
        private var want = 0
        private var buf = ByteArray(0)
        private var nextSeq = 0
        private var open = false

        /** Feed one notification. Returns an event when a reply is complete. */
        fun feed(d: ByteArray): Event? {
            if (d.isEmpty()) return null
            val h = d.u8(0)
            if (h and 0x80 != 0) {                    // a first frame
                if (d.size < 3) throw FramingFailure("length")
                val len = (d.u8(1) shl 8) or d.u8(2)
                if (len > MAX_BODY) throw FramingFailure("length")
                cmd = h; want = len
                buf = d.copyOfRange(3, minOf(d.size, 3 + len)); nextSeq = 0; open = true
            } else {                                  // a continuation
                if (!open) throw FramingFailure("sequence")
                if (h != nextSeq) { open = false; throw FramingFailure("sequence") }
                nextSeq = (nextSeq + 1) and 0xFF
                buf += d.copyOfRange(1, minOf(d.size, 1 + (want - buf.size)))
            }
            if (buf.size < want) return null
            open = false
            return when (cmd) {
                CMD_KEEPALIVE -> Event.Keepalive(if (buf.isEmpty()) 0 else buf.u8(0))
                CMD_MSG -> Event.Message(buf)
                CMD_ANSWER -> Event.Answer(buf)
                CMD_PING -> Event.Ping(buf)
                CMD_ERROR -> Event.Error(if (buf.isEmpty()) 0x7F else buf.u8(0))
                else -> throw FramingFailure("unexpected command 0x%02X".format(cmd))
            }
        }
    }

    // ---- Requests (CTAP2 bodies, protocol doc "CTAP2 bodies")

    val getInfo: ByteArray = bytesOf(0x04)

    fun getAssertion(rpId: String, clientDataHash: ByteArray, allow: List<ByteArray>, uv: Boolean): ByteArray {
        val m = ArrayList<Pair<Cbor, Cbor>>()
        m.add(Cbor.int(1) to Cbor.Text(rpId))
        m.add(Cbor.int(2) to Cbor.Bytes(clientDataHash))
        if (allow.isNotEmpty()) {
            m.add(Cbor.int(3) to Cbor.Array(allow.map { Cbor.map(Cbor.Text("type") to Cbor.Text("public-key"), Cbor.Text("id") to Cbor.Bytes(it)) }))
        }
        m.add(Cbor.int(5) to Cbor.map(Cbor.Text("up") to Cbor.Bool(true), Cbor.Text("uv") to Cbor.Bool(uv)))
        return bytesOf(0x02) + Cbor.Map(m).encoded()
    }

    fun makeCredential(rpId: String, clientDataHash: ByteArray, userHandle: ByteArray, userName: String, algorithms: List<Int>): ByteArray {
        val algs = if (algorithms.isEmpty()) listOf(-7) else algorithms
        val m = Cbor.map(
            Cbor.int(1) to Cbor.Bytes(clientDataHash),
            Cbor.int(2) to Cbor.map(Cbor.Text("id") to Cbor.Text(rpId)),
            Cbor.int(3) to Cbor.map(Cbor.Text("id") to Cbor.Bytes(userHandle), Cbor.Text("name") to Cbor.Text(userName), Cbor.Text("displayName") to Cbor.Text(userName)),
            Cbor.int(4) to Cbor.Array(algs.map { Cbor.map(Cbor.Text("alg") to Cbor.int(it), Cbor.Text("type") to Cbor.Text("public-key")) }),
            Cbor.int(7) to Cbor.map(Cbor.Text("rk") to Cbor.Bool(true)),
        )
        return bytesOf(0x01) + m.encoded()
    }

    // ---- Responses

    /** A CTAP2 error status from the KEY. */
    class Status(val status: Int) : Exception("CTAP status 0x%02X".format(status))
    class Malformed(why: String) : Exception(why)

    class Assertion(val credentialId: ByteArray, val authenticatorData: ByteArray, val signature: ByteArray, val userHandle: ByteArray)
    class Registration(val credentialId: ByteArray, val attestationObject: ByteArray, val fmt: String, val authenticatorData: ByteArray)

    private fun body(resp: ByteArray): Cbor {
        if (resp.isEmpty()) throw Malformed("empty reply")
        if (resp.u8(0) != 0x00) throw Status(resp.u8(0))
        try { return Cbor.decode(resp.copyOfRange(1, resp.size)) } catch (e: Cbor.DecodeError) { throw Malformed("CBOR: ${e.message}") }
    }

    /** With an allow list the KEY's reply has no user (4): the caller supplies the handle it holds. */
    fun parseAssertion(resp: ByteArray): Assertion {
        val m = body(resp)
        val auth = m[2]?.data
        val sig = m[3]?.data
        if (auth == null || sig == null) throw Malformed("no authData or signature")
        val cred = m[1]?.get("id")?.data ?: throw Malformed("no credential id")
        return Assertion(cred, auth, sig, m[4]?.get("id")?.data ?: ByteArray(0))
    }

    /** `passAttestation` false (the default) hands the phone "none" with an empty
     *  statement, as the iPhone app does and as WebAuthn lets a client do.
     *  true passes the KEY's own statement through. */
    fun parseRegistration(resp: ByteArray, passAttestation: Boolean = false): Registration {
        val m = body(resp)
        val fmt = m[1]?.string
        val auth = m[2]?.data
        val att = m[3]
        if (fmt == null || auth == null || att == null) throw Malformed("no fmt, authData or attStmt")
        val cred = credentialId(auth) ?: throw Malformed("no attested credential in authData")
        val obj = Cbor.map(
            Cbor.Text("fmt") to Cbor.Text(if (passAttestation) fmt else "none"),
            Cbor.Text("attStmt") to (if (passAttestation) att else Cbor.Map(emptyList())),
            Cbor.Text("authData") to Cbor.Bytes(auth),
        ).encoded()
        return Registration(cred, obj, fmt, auth)
    }

    /** authData: rpIdHash 32 | flags 1 | signCount 4 | [AAGUID 16 | credIdLen 2 BE | credId | pubKey] */
    fun credentialId(authData: ByteArray): ByteArray? {
        if (authData.size < 55 || authData.u8(32) and 0x40 == 0) return null   // AT flag
        val n = (authData.u8(53) shl 8) or authData.u8(54)
        if (n <= 0 || authData.size < 55 + n) return null
        return authData.copyOfRange(55, 55 + n)
    }

    /** The new passkey's public key from authData, as the COSE map the KEY wrote. */
    fun coseKey(authData: ByteArray): Cbor? {
        val id = credentialId(authData) ?: return null
        return try { Cbor.decodeFirst(authData, 55 + id.size).first } catch (e: Cbor.DecodeError) { null }
    }

    /** A P-256 COSE key (kty 2, crv 1) as DER SubjectPublicKeyInfo, with its algorithm; null for anything else. */
    fun spki(cose: Cbor): Pair<ByteArray, Int>? {
        val alg = cose[3]?.long?.toInt() ?: return null
        val x = cose[-2]?.data
        val y = cose[-3]?.data
        if (cose[1]?.long != 2L || cose[-1]?.long != 1L || x == null || y == null || x.size != 32 || y.size != 32) return null
        val prefix = "3059301306072a8648ce3d020106082a8648ce3d030107034200".unhex()
        return (prefix + bytesOf(0x04) + x + y) to alg
    }

    // ---- Checking the KEY's authenticator data before the phone sees it

    /** authData: rpIdHash 32 | flags 1 | signCount 4 | ...  Flags: UP 0x01, UV 0x04, BE 0x08, BS 0x10, AT 0x40, ED 0x80. */
    class AuthCheck(val rpHashMatches: Boolean, val flags: Int, val signCount: Long, val aaguid: ByteArray?) {
        val up: Boolean get() = flags and 0x01 != 0
        val uv: Boolean get() = flags and 0x04 != 0
        val at: Boolean get() = flags and 0x40 != 0

        /** Reasons the phone or the site would refuse it; empty when it looks right. */
        fun problems(uvRequired: Boolean, creating: Boolean): List<String> {
            val p = ArrayList<String>()
            if (!rpHashMatches) p.add("the KEY signed for a different site name than the phone asked for")
            if (!up) p.add("the KEY's reply doesn't say you pressed it")
            if (uvRequired && !uv) p.add("the site needs the PIN checked, and the KEY's reply doesn't say it was")
            if (creating && !at) p.add("the KEY's reply has no new passkey in it")
            return p
        }
    }

    fun check(authData: ByteArray, rpId: String): AuthCheck? {
        if (authData.size < 37) return null
        val want = sha256(rpId.toByteArray())
        val count = (authData.u8(33).toLong() shl 24) or (authData.u8(34).toLong() shl 16) or (authData.u8(35).toLong() shl 8) or authData.u8(36).toLong()
        val aaguid = if (authData.u8(32) and 0x40 != 0 && authData.size >= 53) authData.copyOfRange(37, 53) else null
        return AuthCheck(authData.copyOfRange(0, 32).contentEquals(want), authData.u8(32), count, aaguid)
    }

    fun sha256(d: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(d)

    /** What a CTAP2 status means, in plain words. */
    fun statusText(s: Int, creating: Boolean): String = when (s) {
        0x27 -> if (creating) "You said no on the KEY. No passkey was made." else "You said no on the KEY."
        0x2F -> "Nobody pressed the KEY in time. Try again."
        0x2E -> "There's no passkey on your KEY for this site."
        0x19 -> "Your KEY already has a passkey for this account."
        0x31, 0x36 -> "Enter the passkey PIN on your KEY, then try again."
        0x28 -> "Your KEY has no room for another passkey."
        0x2D -> "Cancelled."
        else -> "The KEY couldn't do it (CTAP status 0x%02X).".format(s)
    }
}
