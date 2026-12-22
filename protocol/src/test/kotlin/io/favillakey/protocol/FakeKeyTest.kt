// A pretend KEY on the other end of the wire, written from the protocol doc:
// pairing, the MAC, the counter rule, encrypted answers, a FILL that answers
// twice and a CTAP request with keepalives. The session code talks to it as it
// will to a KEY over Bluetooth.
package io.favillakey.protocol

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class FakeKey(private val perNotify: Int = 3) : KeyWire {
    override val perWrite = 4
    var notify: (ByteArray) -> Unit = {}
    var windowOpen = true
    var paired: Credentials? = null
    var lastCtr = 0L
    var clock = 0L
    var life = 2
    val saved = ArrayList<String>()
    val shown = ArrayList<String>()
    var apiBody = ByteArray(0)
    val apiPaths = ArrayList<String>()
    private val reasm = AppChannel.Reassembler(AppChannel.MSG_MAX_API)
    private val keyPair = P256.generate()
    private val clientId = "c1c2c3c4c5c6c7c8".unhex()
    private var commit: ByteArray? = null
    var code = ""
    /** 11il: false = a KEY before short breach lines (answers 0x07 to them). */
    var takesShort = true
    val healthBodies = ArrayList<ByteArray>()

    override suspend fun write(value: ByteArray) {
        require(value.size % 64 == 0 && value.size <= perWrite * 64) { "whole reports, up to $perWrite per write" }
        for (m in reasm.feed(value)) handle(m)
    }

    private fun send(msg: ByteArray) { for (w in AppChannel.writes(msg, perNotify, AppChannel.MSG_MAX_API)) notify(w) }

    private fun answer(rsp: Int, ctr: Long, body: ByteArray, c: Credentials) {
        val b = if (rsp in AppChannel.encrypted) AppChannel.keystream(body, rsp, ctr, c) else body
        val m = bytesOf(rsp) + c.clientId + le32(ctr) + b
        send(m + hmac(c.key, "RSP".toByteArray() + m).copyOf(16))
    }

    private fun handle(m: ByteArray) {
        val cmd = m.u8(0)
        if (cmd == AppChannel.PAIR_COMMIT) {
            if (!windowOpen) { send(bytesOf(0xBF, cmd, 0x0A)); return }
            commit = m.copyOfRange(1, m.size)
            send(bytesOf(AppChannel.R_PAIR_KEY) + keyPair.second + clientId)
            return
        }
        if (cmd == AppChannel.PAIR_REVEAL) {
            val extPub = m.copyOfRange(1, 66); val nonce = m.copyOfRange(66, 82)
            if (!hmac("FAVILLA-COMMIT-1".toByteArray(), extPub + nonce).contentEquals(commit)) { send(bytesOf(0xBF, cmd, 0x07)); return }
            val z = P256.shared(keyPair.first, P256.publicKey(extPub))
            val prk = hmac("FAVILLA-CHAN-1".toByteArray(), z)
            val k = hmac(prk, "key".toByteArray() + extPub + keyPair.second + bytesOf(1))
            val t = hmac(prk, "code".toByteArray() + extPub + keyPair.second + bytesOf(1))
            code = "%06d".format(((t.u8(0).toLong() shl 24) or (t.u8(1).toLong() shl 16) or (t.u8(2).toLong() shl 8) or t.u8(3).toLong()) % 1_000_000)
            val c = Credentials(k, clientId)
            paired = c; lastCtr = 0
            answer(AppChannel.R_PAIR_DONE, 0, bytesOf(0x00), c)
            return
        }
        val c = paired
        if (c == null || m.size < 29 || !m.copyOfRange(1, 9).contentEquals(c.clientId)) { send(bytesOf(0xBF, cmd, 0x08)); return }
        val head = m.copyOfRange(0, m.size - 16)
        if (!hmac(c.key, "REQ".toByteArray() + head).copyOf(16).contentEquals(m.copyOfRange(m.size - 16, m.size))) { send(bytesOf(0xBF, cmd, 0x08)); return }
        val ctr = head.u8(9).toLong() or (head.u8(10).toLong() shl 8) or (head.u8(11).toLong() shl 16) or (head.u8(12).toLong() shl 24)
        if (ctr <= lastCtr) { answer(0xBF, ctr, bytesOf(0x09) + le32(lastCtr), c); return }
        lastCtr = ctr
        var body = head.copyOfRange(13, head.size)
        if (cmd in AppChannel.encryptedRequests) body = AppChannel.keystream(body, cmd, ctr, c)
        fun t(s: String) = bytesOf(s.length) + s.toByteArray()
        when (cmd) {
            AppChannel.C_TIME -> { clock = body.fold(0L) { a, b -> (a shl 8) or (b.toLong() and 0xFF) }; answer(0xB1, ctr, bytesOf(0), c) }
            AppChannel.C_HELLO -> answer(0xB0, ctr, bytesOf(0, life) + "11ht\u0000\u0000\u0000\u0000".toByteArray() + "9192939495969798".unhex(), c)
            AppChannel.C_FILL -> {
                shown.add(Reader(body).text())
                answer(0xB1, ctr, bytesOf(0), c)
                answer(0xB3, ctr, bytesOf(0) + t("you@example.com") + t("correct horse"), c)
            }
            AppChannel.C_CTAP -> {
                answer(0xB5, ctr, bytesOf(0x01), c); answer(0xB5, ctr, bytesOf(0x02), c)
                answer(0xB4, ctr, bytesOf(0x00) + Cbor.map(Cbor.int(1) to Cbor.Bytes(body)).encoded(), c)
            }
            AppChannel.C_LIST -> {
                val start = (body.u8(0) shl 8) or body.u8(1)
                val id = "0102030405060708".unhex()
                val row = bytesOf(0x04) + t("site$start.example") + t("you") + bytesOf(0x47) + id + le32(1796169600) + bytesOf(0)
                answer(0xB6, ctr, bytesOf(0, 0, 3, 1) + row + bytesOf(if (start < 2) 1 else 0), c)
            }
            AppChannel.C_PW_SAVE -> { val r = Reader(body, 8); saved.add(r.text() + "|" + r.text() + "|" + r.text()); answer(0xB1, ctr, bytesOf(0), c) }
            AppChannel.C_PW_RESULT -> answer(0xB1, ctr, bytesOf(1) + ByteArray(8) + bytesOf(0, 0, 0), c)
            AppChannel.C_GEN_PW -> answer(0xC1, ctr, bytesOf(0) + t("Made-On-The-KEY-0001"), c)
            AppChannel.C_DUP_COUNT -> answer(0xC5, ctr, bytesOf(0, 2, 0, 1, 0, 0, 0), c)
            AppChannel.C_OTP -> answer(0xB7, ctr, bytesOf(0, 6) + "654321".toByteArray(), c)
            AppChannel.C_API -> {
                val n = body.u8(1) or (body.u8(2) shl 8)
                apiPaths.add(String(body.copyOfRange(3, 3 + n)))
                answer(0xB8, ctr, bytesOf(200, 0, 0x01, apiBody.size and 0xFF, apiBody.size shr 8) + apiBody, c)
            }
            AppChannel.C_FIND -> answer(0xC2, ctr, bytesOf(4, 0), c)       // not in VAULT mode
            AppChannel.C_HEALTH -> {
                healthBodies.add(body)
                val short = body.size >= 5 && (body.u8(4) and 0x40) != 0
                if (short && !takesShort) answer(0xBF, ctr, bytesOf(0x07), c)
                else answer(AppChannel.R_HEALTH, ctr, bytesOf(0, 3, 0, 0), c)
            }
            else -> answer(0xBF, ctr, bytesOf(0x07), c)
        }
    }
}

class MemoryCounter(var v: Long = 0) : CounterStore {
    override fun next(): Long { v += 1; return v }
    override fun raiseAbove(floor: Long) { if (v <= floor) v = floor }
}

class FakeKeyTest {
    private fun pair(key: FakeKey): Credentials = runBlocking {
        val p = KeyPairing(key)
        key.notify = { p.onNotify(it) }
        var shownCode = ""
        val c = p.run { shownCode = it }
        assertEquals(AppChannel.spaced(key.code), shownCode)
        assertEquals(key.paired, c)
        c
    }

    @Test fun pairThenTalk() = runBlocking {
        val key = FakeKey()
        val creds = pair(key)
        val counter = MemoryCounter()
        val ch = KeyChannel(key, creds, counter, now = { 1796169600L })
        var trusted = 0
        ch.onTrusted = { trusted++ }
        key.notify = { ch.onNotify(it) }
        ch.start()
        assertEquals(1796169600L, key.clock)                 // TIME after every connect, before anything else
        assertTrue(trusted > 0)
        val h = ch.hello()
        assertTrue(h.isVault); assertEquals("11ht", h.drop)
        var asked = false
        val login = ch.fill("example.com") { asked = true }
        assertTrue(asked); assertEquals("you@example.com", login.user); assertEquals("correct horse", login.password)
        assertEquals(listOf("example.com"), key.shown)
        var waiting = false
        val reply = ch.ctap(Ctap.getInfo) { waiting = true }
        assertTrue(waiting); assertEquals(0x00, reply.u8(0))
        assertArrayEquals(Ctap.getInfo, Cbor.decode(reply.copyOfRange(1, reply.size))[1]?.data)
        val all = ch.list()
        assertEquals(listOf("site0.example", "site1.example", "site2.example"), all.map { it.site })
        assertEquals("Made-On-The-KEY-0001", ch.genPw())
        assertEquals(0, ch.ask(AppChannel.C_PW_SAVE, AppChannel.pwSaveBody(null, "example.com", "you", "Made-On-The-KEY-0001", flags = 1)))
        assertEquals(listOf("example.com|you|Made-On-The-KEY-0001"), key.saved)   // the body crossed encrypted and came out whole
        assertEquals(1, ch.pwResult().state)
        assertEquals(2, ch.dupCount().extras)
        assertEquals("654321", ch.otp("example.com"))
        try { ch.find("example.com"); fail("not VAULT") } catch (e: KeyFailure) { assertTrue(e.text.contains("NOSTR mode")) }
    }

    private fun channel(key: FakeKey): KeyChannel = runBlocking {
        val ch = KeyChannel(key, pair(key), MemoryCounter(), now = { 1796169600L })
        key.notify = { ch.onNotify(it) }
        ch.start()
        ch
    }
    private fun n(b: ByteArray) = b.u8(3) or (b.u8(4) shl 8)

    // Firmware issue #143 (KEY 11il): breach lists go as 5 bytes a line.
    @Test fun aBreachListGoesShortToAKeyThatTakesIt() = runBlocking {
        val key = FakeKey(); val ch = channel(key)
        val suffixes = (0 until 1500).map { "%035X".format(it) }
        val (left, parts) = ch.healthBucket("5BAA6", suffixes)
        assertEquals(3, left); assertEquals(2, parts)
        assertEquals(listOf(1000 or 0xC000, 500 or 0x4000), key.healthBodies.map { n(it) })
        assertEquals(listOf(5 + 5000, 5 + 2500), key.healthBodies.map { it.size })
        assertTrue(ch.healthShort)
    }

    @Test fun anOlderKeyGetsTheWholeListAgainLongAndStaysLong() = runBlocking {
        val key = FakeKey(); key.takesShort = false
        val ch = channel(key)
        val suffixes = (0 until 1500).map { "%035X".format(it) }
        val (_, parts) = ch.healthBucket("5BAA6", suffixes)
        assertEquals(2, parts)
        // one short part refused, then the whole list long: nothing short after that
        assertEquals(listOf(1000 or 0xC000, 1000 or 0x8000, 500), key.healthBodies.map { n(it) })
        assertFalse(ch.healthShort)
        key.healthBodies.clear()
        ch.healthBucket("ABCDE", suffixes.take(100))
        assertEquals(listOf(100), key.healthBodies.map { n(it) })
        assertEquals(5 + 100 * 18, key.healthBodies[0].size)
    }

    @Test fun aShortListIsNeverSent() = runBlocking {
        val key = FakeKey(); val ch = channel(key)
        try { ch.healthBucket("5BAA6", (0 until 99).map { "%035X".format(it) }); fail("sent") }
        catch (e: KeyFailure) { assertEquals(AppChannel.hibpUnreached, e.text) }
        assertTrue(key.healthBodies.isEmpty())
    }

    @Test fun aReplayRefusalRaisesTheCounterAndGoesAgain() = runBlocking {
        val key = FakeKey()
        val creds = pair(key)
        key.lastCtr = 500                                    // another part of the app got ahead of this counter
        val counter = MemoryCounter(3)
        val ch = KeyChannel(key, creds, counter)
        key.notify = { ch.onNotify(it) }
        assertTrue(ch.hello().isVault)
        assertEquals(501L, counter.v)
    }

    @Test fun aKeyThatForgotThisPhoneSaysSo() = runBlocking {
        val key = FakeKey()
        val creds = pair(key)
        key.paired = null                                    // Forget phones on the KEY
        val ch = KeyChannel(key, creds, MemoryCounter())
        key.notify = { ch.onNotify(it) }
        try { ch.start(); fail("TIME must surface the refusal") } catch (e: KeyRefused) { assertEquals(0x08, e.status) }
    }

    @Test fun anotherKeysAnswerIsNotTrusted() = runBlocking {
        val key = FakeKey()
        pair(key)
        val wrong = Credentials(ByteArray(32) { 7 }, key.paired!!.clientId)
        val ch = KeyChannel(key, wrong, MemoryCounter())
        var trusted = 0
        ch.onTrusted = { trusted++ }
        key.notify = { ch.onNotify(it) }
        try { ch.request(AppChannel.C_HELLO, timeoutMs = 300); fail() } catch (e: KeyFailure) {}
        assertEquals(0, trusted)
    }

    @Test fun noPairingWindow() = runBlocking {
        val key = FakeKey(); key.windowOpen = false
        val p = KeyPairing(key)
        key.notify = { p.onNotify(it) }
        try { p.run {}; fail() } catch (e: KeyFailure) { assertTrue(e.text.contains("Pair a phone isn't open")) }
    }

    @Test fun noAnswerIsASentence() = runBlocking {
        val silent = object : KeyWire { override val perWrite = 1; override suspend fun write(value: ByteArray) {} }
        val ch = KeyChannel(silent, Credentials(ByteArray(32), ByteArray(8)), MemoryCounter())
        ch.start()                                            // a silent TIME is not a reason to stop
        try { ch.request(AppChannel.C_HELLO, timeoutMs = 100); fail() } catch (e: KeyFailure) { assertEquals("The KEY didn't answer.", e.text) }
    }
}
