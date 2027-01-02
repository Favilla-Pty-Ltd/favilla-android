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

    // ---- a code the KEY scanned itself (KEY 11js): the firmware's worked example, tests/app_chan_vector.py

    private val chCreds = Credentials(ByteArray(32) { it.toByte() }, "0102030405060708".unhex())
    private val scannedPlain = ("0107436f7261636c65" + "11".repeat(32) + "22".repeat(32) + "02" +
        "167773733a2f2f72656c61792e6e697034362e636f6d2f" + "1b7773733a2f2f6275636b65742e636f7261636c652e736f6369616c").unhex()

    @Test fun theScannedRequestAndAnswerMatchTheFirmwaresExample() {
        assertEquals("6201020304050607080b000000799871f3fbb29afd33764ff0e9bcdf09", AppChannel.request(SignIn.C_SCANNED, chCreds, 11, ByteArray(0)).hex())
        val a = AppChannel.open(("ca01020304050607080b0000004c5ad8465559279f54a7055e73431431f5915b7efdfc4a189ecaac141390a54a1ba1590e276757766363185dd9d94385d99d2df8c54596cc43f62f32ebd47a4e3c48e1146a2e768425729cd82262ecf3c3ee01cc298a77d0e6759ae66190f094f62de86ccc88e4d8d95f1d18b6cc7c16150ded5fa276d513b2d74cef7e23eacf04140f7d79822c4c317d2de1ee").unhex(), chCreds)
        assertEquals(SignIn.R_SCANNED, a.rsp)
        assertArrayEquals(scannedPlain, a.body)
        val app = (SignIn.parseScanned(a.body) as SignIn.ScannedAnswer.Ready).app
        assertEquals("Coracle", app.name); assertEquals("11".repeat(32), app.client); assertEquals("22".repeat(32), app.bunkerKey)
        assertEquals(listOf("wss://relay.nip46.com", "wss://bucket.coracle.social"), app.relays)
        assertTrue(SignIn.R_SCANNED in AppChannel.encrypted); assertFalse(SignIn.C_SCANNED in AppChannel.encryptedRequests)
    }

    @Test fun aScannedAnswerThatIsNotOneIsRefused() {
        assertTrue(SignIn.parseScanned(byteArrayOf(0)) is SignIn.ScannedAnswer.NotReady)
        assertTrue(SignIn.parseScanned(byteArrayOf(4)) is SignIn.ScannedAnswer.None)
        assertNull(SignIn.parseScanned(ByteArray(0)))
        assertNull(SignIn.parseScanned(byteArrayOf(0, 0)))
        assertNull(SignIn.parseScanned(byteArrayOf(9)))
        assertNull(SignIn.parseScanned(scannedPlain.copyOfRange(0, scannedPlain.size - 1)))           // cut short
        assertNull(SignIn.parseScanned(scannedPlain + byteArrayOf(0)))                                // bytes left over
        val head = ("0101" + "41" + "11".repeat(32) + "22".repeat(32)).unhex()
        assertNull(SignIn.parseScanned(head + byteArrayOf(0)))                                        // no relay
        assertNull(SignIn.parseScanned(head + byteArrayOf(4)))                                        // four relays
        assertNull(SignIn.parseScanned(head + byteArrayOf(1, 12) + "ws://a.examp".toByteArray()))    // not wss
        assertNotNull(SignIn.parseScanned(head + byteArrayOf(1, 15) + "wss://a.example".toByteArray()))
    }

    @Test fun theNudgeSaysWhenToAsk() {
        assertTrue(Bunker.decodeNudge(byteArrayOf(1, 0, 0, 0, 1, 0x08, 1))!!.scanned)
        assertTrue(Bunker.decodeNudge(byteArrayOf(1, 0, 0, 0, 0, 0x0B))!!.scanned)
        assertFalse(Bunker.decodeNudge(byteArrayOf(1, 0, 0, 0, 1, 0x07, 1))!!.scanned)
        assertFalse(Bunker.decodeNudge(byteArrayOf(1, 0, 0, 0, 1))!!.scanned)                        // an older KEY's five bytes
    }

    @Test fun scannedIsAskedUntilTheKeyIsReady() = runBlocking {
        var n = 0
        val app = SignIn.scanned({ cmd, body -> assertEquals(0x62, cmd); assertEquals(0, body.size); if (++n < 3) ack(0xCA, byteArrayOf(0)) else ack(0xCA, scannedPlain) }, pollMs = 1)
        assertEquals("Coracle", app!!.name); assertEquals(3, n)
        assertNull(SignIn.scanned({ _, _ -> ack(0xCA, byteArrayOf(4)) }, pollMs = 1))                 // nothing for this install
        assertNull(SignIn.scanned({ _, _ -> ack(0xBF, byteArrayOf(0x07)) }, pollMs = 1))              // a KEY before 11js
        assertNull(SignIn.scanned({ _, _ -> ack(0xCA, byteArrayOf(0)) }, tries = 3, pollMs = 1))      // never ready
        try { SignIn.scanned({ _, _ -> ack(0xBF, byteArrayOf(0x05)) }, pollMs = 1); fail() } catch (e: KeyFailure) { assertTrue(e.text.contains("locked")) }
        try { SignIn.scanned({ _, _ -> ack(0xCA, byteArrayOf(1, 2)) }, pollMs = 1); fail() } catch (e: KeyFailure) { assertTrue(e.text.contains("couldn't be read")) }
    }

    @Test fun aScannedAppsRelaysAreKeptLikeARequests() {
        val lines = SignIn.withRelays("", "11".repeat(32), listOf("wss://relay.nip46.com", "wss://bucket.coracle.social"))
        assertEquals(listOf("wss://relay.nip46.com", "wss://bucket.coracle.social"), SignIn.extraRelays(lines, listOf("wss://relay.favillakey.io")))
        // scanned again with other relays: its line is replaced
        assertEquals(listOf("wss://nos.lol"), SignIn.extraRelays(SignIn.withRelays(lines, "11".repeat(32).uppercase(), listOf("wss://nos.lol")), emptyList()))
    }

    // ---- the order of work after a sign-in (the bench of 1 Jan 2027); the same checks as the iPhone app's

    @Test fun aFailedPollDoesNotEndTheRun() = runBlocking {
        val client = "11".repeat(32); val bunkerKey = "22".repeat(32)
        fun message(pubkey: String, to: String) = """["EVENT",{"id":"${"ab".repeat(32)}","pubkey":"$pubkey","kind":24133,"tags":[["p","$to"]],"content":"x","created_at":1,"sig":"${"00".repeat(64)}"}]"""
        val answer = message(bunkerKey, client); val other = message("33".repeat(32), client)
        // A timeout, the KEY busy, an empty outbox, another app's reply: then the answer.
        val script: List<(() -> AppChannel.Answer)> = listOf(
            { throw KeyFailure("no answer") }, { ack(0xBF, byteArrayOf(0x06)) }, { ack(0xB9, replies(false, emptyList())) },
            { ack(0xB9, replies(false, listOf(other))) }, { ack(0xB9, replies(false, listOf(answer))) })
        var n = 0; var strays = 0
        val got = SignIn.collect({ _, _ -> script[minOf(n++, script.size - 1)]() }, bunkerKey, client, ms = 5000, pauseMs = 1) { strays++ }
        assertEquals(answer, got); assertEquals(1, strays); assertEquals(5, n)
        var m = 0
        assertNull(SignIn.collect({ _, _ -> m++; if (m % 2 == 0) ack(0xBF, byteArrayOf(0x06)) else throw KeyFailure("no answer") }, bunkerKey, client, ms = 200, pauseMs = 1))
        assertTrue(m >= 3)                                                                            // it kept asking until the time was up

        // Another poll takes the answer first (the bench of 1 Jan 2027): it is kept for the run.
        fun reply(id: String) = """["EVENT",{"id":"${id.repeat(32)}","pubkey":"$bunkerKey","kind":24133,"tags":[["p","$client"]],"content":"y","created_at":2,"sig":"${"00".repeat(64)}"}]"""
        SignIn.Answers.forgetAll()
        assertEquals(listOf(answer, other), SignIn.Answers.sift(listOf(answer, other)))               // nothing expected
        SignIn.Answers.expect(client, bunkerKey)
        assertEquals(listOf(other), SignIn.Answers.sift(listOf(other, answer)))
        var asked = 0
        assertEquals(answer, SignIn.collect({ _, _ -> asked++; ack(0xB9, replies(false, emptyList())) }, bunkerKey, client, ms = 2000, pauseMs = 1))
        assertEquals(0, asked)                                                                        // without asking the KEY
        assertNull(SignIn.Answers.take(client, bunkerKey))                                            // given once
        // The bench of 2 Jan 2027: the app's own replies come from the same bunker key to the same client.
        assertEquals(listOf(reply("cd"), reply("ef")), SignIn.Answers.sift(listOf(reply("cd"), answer, reply("ef"))))
        SignIn.Answers.settle(client, bunkerKey)
        assertEquals(listOf(reply("cd"), other), SignIn.Answers.sift(listOf(answer, reply("cd"), other)))
        // The run's own poll finds the answer: the same rule from then on.
        SignIn.Answers.forgetAll()
        SignIn.Answers.expect(client, bunkerKey)
        assertEquals(answer, SignIn.collect({ _, _ -> ack(0xB9, replies(false, listOf(answer))) }, bunkerKey, client, ms = 2000, pauseMs = 1))
        assertEquals(listOf(reply("cd")), SignIn.Answers.sift(listOf(answer, reply("cd"))))
        // A run that never saw an answer holds nothing back afterwards.
        SignIn.Answers.forgetAll()
        SignIn.Answers.expect(client, bunkerKey)
        SignIn.Answers.settle(client, bunkerKey)
        assertEquals(listOf(reply("cd")), SignIn.Answers.sift(listOf(reply("cd"))))
        SignIn.Answers.forgetAll()

        val lines = SignIn.withRelays("", client, listOf("wss://relay.nip46.com"))
        assertTrue(SignIn.forSignedInApp(answer, lines))
        assertFalse(SignIn.forSignedInApp(message(bunkerKey, "44".repeat(32)), lines))
        assertFalse(SignIn.forSignedInApp(answer, ""))
    }

    @Test fun thePagesWordsAreTheIphoneApps() {
        assertEquals("Sent. Waiting for Coracle. If it is on this phone, go back to it now.", SignIn.Words.waiting("Coracle"))
        assertEquals("Waiting for the app", SignIn.Words.waitingTitle(""))
        assertEquals("Coracle is signed in. It has asked your KEY its first question.", SignIn.Words.signedIn("Coracle"))
        assertEquals("Coracle has not answered. Reload its page and scan the new code with your KEY.", SignIn.Words.silent("Coracle", byKey = true))
        assertEquals("The app has not answered. Reload its page and scan the new code.", SignIn.Words.silent("", byKey = false))
        assertEquals(25_000L, SignIn.Words.PATIENCE_MS)
    }

    @Test fun aRelayThatDidNotAnswer() {
        val w = SignIn.Words
        assertEquals("bucket.coracle.social", w.host("wss://bucket.coracle.social/"))
        assertEquals("relay.example/path", w.host("wss://relay.example/path"))
        assertEquals("bucket.coracle.social did not answer. In noStrudel, choose another Connection Relay and scan the new code.",
            w.relaysFailed("noStrudel", listOf("wss://bucket.coracle.social/")))
        assertEquals("None of the app's relays answered (a.example, b.example). In the app, choose another Connection Relay and scan the new code.",
            w.relaysFailed("", listOf("wss://a.example", "wss://b.example")))
        assertFalse(w.relaysFailed("X", listOf("wss://a.example")).contains("internet"))
        assertEquals("a.example: no answer in 6 s; b.example: no reason", w.faultLine(listOf("wss://a.example/" to "no answer in 6 s", "wss://b.example" to "")))
        assertEquals(300_000L, w.HOLDS_MS); assertEquals(20_000L, w.RETRY_MS)
        assertEquals("It will be able to ask your KEY to sign as you. It cannot read your messages unless you turn that on.", w.WHAT_IT_CAN_DO)
        assertEquals(w.WHAT_IT_CAN_DO, BunkerLink.Words.WHAT_IT_IS)
        var t = 1_000_000L
        val kept = SignIn.Kept(w.HOLDS_MS) { t }
        val r = SignIn.parse("nostrconnect://" + "ab".repeat(32) + "?relay=wss%3A%2F%2Fa.example&secret=s")!!
        kept.put(r, "x")
        t += 299_000; assertEquals("x", kept.get(r))
        t += 2_000; assertNull(kept.get(r))
    }
}
