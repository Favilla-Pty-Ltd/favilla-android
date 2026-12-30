// Sign in with Favilla (firmware issue #183, KEY 11jh). Held to sign_in_vectors.json, the same file as the
// iPhone app's Tests/sign_in_vectors.json. Not run against a KEY.
package io.favillakey.protocol

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SignInTest {
    @Suppress("UNCHECKED_CAST")
    private val cases: List<Map<String, Any?>> by lazy { MiniJson.obj(javaClass.getResource("/sign_in_vectors.json")!!.readText())!!["cases"] as List<Map<String, Any?>> }
    private val client = "ab".repeat(32)
    private val good = "nostrconnect://$client?relay=wss%3A%2F%2Frelay.favillakey.io&relay=wss%3A%2F%2Fnos.lol&secret=0123456789abcdef&name=Nostr%20Vault&callback=nostrvault%3A%2F%2Fback"
    private val bunkerSecret = ByteArray(32) { (it + 40).toByte() }
    private val bunkerKey = SchnorrEC.xonly(bunkerSecret)!!.hex()

    private fun ack(rsp: Int, body: ByteArray) = AppChannel.Answer(rsp, 1, body)
    private fun replies(more: Boolean, msgs: List<String>): ByteArray {
        var b = byteArrayOf((if (more) 1 else 0).toByte(), msgs.size.toByte())
        for (m in msgs) { val u = m.toByteArray(); b += byteArrayOf((u.size and 0xFF).toByte(), (u.size shr 8).toByte()) + u }
        return b
    }
    private fun answer(from: ByteArray = bunkerSecret, to: String = client, kind: Int = 24133) =
        "[\"EVENT\"," + LinkEvent.signed(from, 1_800_000_000, kind, listOf(listOf("p", to)), "sealed", ByteArray(32) { 9 })!!.json + "]"

    @Test fun theVectors() {
        assertTrue(cases.size >= 20)
        for (c in cases) {
            val note = c["note"] as String
            val r = SignIn.parse(c["text"] as String)
            if (c["client"] == null) { assertNull(note, r); continue }
            assertNotNull(note, r); r!!
            assertEquals(note, c["client"], r.client)
            assertEquals(note, c["relays"], r.relays)
            assertEquals(note, c["secret"], r.secret)
            assertEquals(note, c["name"], r.name)
            assertEquals(note, c["callback"], r.callback)
            assertEquals(note, c["label"], String(r.label))
            assertEquals(note, c["body"], SignIn.acceptBody(r).hex())
        }
    }

    @Test fun acceptCrossesEncrypted() { assertTrue(SignIn.C_ACCEPT in AppChannel.encryptedRequests); assertEquals(0x5F, SignIn.C_ACCEPT) }

    @Test fun aCallbackIsHttpsOrAnAppsOwnScheme() {
        assertEquals("myapp://x", SignIn.callback("myapp://x"))
        assertEquals("https://example.com/a?b=c", SignIn.callback(" https://example.com/a?b=c "))
        for (bad in listOf("http://example.com", "javascript:alert(1)", "JavaScript:alert(1)", "data:text/html,x", "file:///etc/passwd", "content://x", "intent://x", "tel:123", "https:example.com", "https:///x",
            "noscheme", ":x", "my app://x", "x:" + "a".repeat(600), "nostrconnect://x", "", "a\nb://x"))
            assertNull(bad, SignIn.callback(bad))
        assertNull(SignIn.callback(null))
    }

    @Test fun theMintResultAfterAcceptIsTheBunkerKeyAlone() {
        val r = SignerMint.parseResult(byteArrayOf(1) + bunkerKey.unhex()) as SignerMint.Result.Allowed
        assertEquals(bunkerKey, r.bunkerKey); assertEquals("", r.secret)
        assertNull(SignerMint.parseResult(byteArrayOf(1) + bunkerKey.unhex() + byteArrayOf(0)))
        // BUNKER_MINT itself never takes an answer without a secret
        val err = runBlocking { try { SignerMint.mint({ cmd, _ -> if (cmd == 0x5C) ack(0xB1, byteArrayOf(0)) else ack(0xC8, byteArrayOf(1) + bunkerKey.unhex()) }, "x".toByteArray(), pollMs = 1); "" } catch (e: KeyFailure) { e.text } }
        assertTrue(err.contains("couldn't be read"))
    }

    @Test fun theAnswerIsToldFromOtherReplies() {
        assertTrue(SignIn.isAnswer(answer(), bunkerKey, client))
        assertTrue(SignIn.isAnswer(answer(), bunkerKey.uppercase(), client.uppercase()))
        assertFalse(SignIn.isAnswer(answer(from = ByteArray(32) { 3 }), bunkerKey, client))     // another key's
        assertFalse(SignIn.isAnswer(answer(to = "cd".repeat(32)), bunkerKey, client))           // to another client
        assertFalse(SignIn.isAnswer(answer(kind = 1), bunkerKey, client))
        assertFalse(SignIn.isAnswer("nothing", bunkerKey, client))
    }

    @Test fun acceptAsksCollectsAndTakesTheAnswer() = runBlocking {
        val r = SignIn.parse(good)!!
        val cmds = ArrayList<Int>(); val shown = ArrayList<Boolean>(); val stray = ArrayList<String>()
        val other = answer(to = "cd".repeat(32))
        var results = 0; var polls = 0
        val (key, msg) = SignIn.accept({ cmd, body ->
            cmds.add(cmd)
            when (cmd) {
                SignIn.C_ACCEPT -> { assertArrayEquals(SignIn.acceptBody(r), body); ack(0xB1, byteArrayOf(0)) }
                SignerMint.C_RESULT -> if (++results < 3) ack(0xC8, byteArrayOf(0, if (results == 1) 0 else 1)) else ack(0xC8, byteArrayOf(1) + bunkerKey.unhex())
                else -> if (++polls == 1) ack(0xB9, replies(true, listOf(other))) else ack(0xB9, replies(false, listOf(answer())))
            }
        }, r, { shown.add(it) }, { stray.add(it) }, pollMs = 1)
        assertEquals(bunkerKey, key); assertEquals(answer(), msg)
        assertEquals(listOf(0x5F, 0x5D, 0x5D, 0x5D, 0x3C, 0x3C), cmds)
        assertEquals(listOf(true, false, true), shown)
        assertEquals(listOf(other), stray)                      // another client's reply is passed on, not lost
    }

    private fun acceptFails(first: AppChannel.Answer, result: AppChannel.Answer? = null, poll: AppChannel.Answer? = null): String = runBlocking {
        try { SignIn.accept({ cmd, _ -> when (cmd) { SignIn.C_ACCEPT -> first; SignerMint.C_RESULT -> result!!; else -> poll!! } }, SignIn.parse(good)!!, pollMs = 1); "" } catch (e: KeyFailure) { e.text }
    }

    @Test fun acceptSaysWhyNot() {
        assertEquals(SignIn.OLD_FIRMWARE, acceptFails(ack(0xBF, byteArrayOf(0x07))))               // a KEY before 11jh
        assertEquals(SignIn.OLD_FIRMWARE, acceptFails(ack(0xB1, byteArrayOf(0x07))))
        assertTrue(acceptFails(ack(0xBF, byteArrayOf(0x05))).contains("locked"))
        assertTrue(acceptFails(ack(0xBF, byteArrayOf(0x04))).contains("Bluetooth mode"))
        assertTrue(acceptFails(ack(0xB1, byteArrayOf(0x0C))).contains("16 apps"))
        assertTrue(acceptFails(ack(0xB1, byteArrayOf(0x06))).contains("15 seconds"))
        assertTrue(acceptFails(ack(0xB1, byteArrayOf(0)), ack(0xC8, byteArrayOf(2))).contains("DECLINE"))
        assertTrue(acceptFails(ack(0xB1, byteArrayOf(0)), ack(0xC8, byteArrayOf(3))).contains("in time"))
        assertTrue(acceptFails(ack(0xB1, byteArrayOf(0)), ack(0xC8, byteArrayOf(4))).contains("no answer waiting"))
        // allowed, but the KEY never hands the answer event over
        assertTrue(acceptFails(ack(0xB1, byteArrayOf(0)), ack(0xC8, byteArrayOf(1) + bunkerKey.unhex()), ack(0xB9, replies(false, emptyList()))).contains("did not hand over"))
    }

    @Test fun theSameRequestAgainWithinAMinuteGetsTheSameAnswer() {
        var t = 1_000_000L
        val kept = SignIn.Kept { t }
        val r = SignIn.parse(good)!!
        assertNull(kept.get(r))
        kept.put(r, "answer")
        t += 59_000; assertEquals("answer", kept.get(r))
        // another secret is another request
        assertNull(kept.get(SignIn.parse(good.replace("0123456789abcdef", "0123456789abcdee"))!!))
        t += 1_000; assertNull(kept.get(r))
    }

    @Test fun theRequestsRelaysAreListenedOnBesideTheKeysOwn() {
        val r = SignIn.parse(good)!!
        val own = listOf("wss://relay.favillakey.io")
        var lines = SignIn.withRelays("", r)
        assertEquals("$client|wss://relay.favillakey.io,wss://nos.lol", lines)
        assertEquals(listOf("wss://nos.lol"), SignIn.extraRelays(lines, own))
        // the same client signing in again replaces its line; another client adds one
        lines = SignIn.withRelays(lines, SignIn.parse(good.replace("nos.lol", "relay.damus.io"))!!)
        assertEquals(listOf("wss://relay.damus.io"), SignIn.extraRelays(lines, own))
        lines = SignIn.withRelays(lines, SignIn.parse(good.replace(client, "cd".repeat(32)))!!)
        assertEquals(listOf("wss://relay.damus.io", "wss://nos.lol"), SignIn.extraRelays(lines, own))
        // a stored line that is not one is ignored
        assertEquals(emptyList<String>(), SignIn.extraRelays("junk\n" + client + "|ws://plain.example,javascript:x", own))
        assertEquals(emptyList<String>(), SignIn.extraRelays("", own))
    }
}
