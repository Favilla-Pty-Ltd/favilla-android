// Signing for other apps on the phone (NIP-55 over the KEY's Bluetooth bunker; firmware issues #181, #182).
// A pretend KEY stands in: it holds the owner's key and one bunker key per app, opens what the client
// sends and answers as the KEY's firmware does. Not run against a KEY.
package io.favillakey.protocol

import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SignerAppsTest {
    private val ownerSecret = ByteArray(32) { (it + 1).toByte() }
    private val owner = SchnorrEC.xonly(ownerSecret)!!.hex()
    private val bunkerSecret = ByteArray(32) { (it + 40).toByte() }
    private val bunkerKey = SchnorrEC.xonly(bunkerSecret)!!.hex()
    private val clientSecret = ByteArray(32) { (it + 90).toByte() }
    private val clientPub = SchnorrEC.xonly(clientSecret)!!.hex()
    private val nonce = ByteArray(32) { 7 }
    private val aux = ByteArray(32) { 9 }
    private val cert = "ab".repeat(32)
    private val app = SignerApp("com.example.client", cert, "Example", clientSecret.hex(), bunkerKey, owner, 1_800_000_000)

    private fun ack(rsp: Int, body: ByteArray) = AppChannel.Answer(rsp, 1, body)
    private fun replies(more: Boolean, msgs: List<String>, drops: List<Pair<String, Int>> = emptyList()): ByteArray {
        var b = byteArrayOf(((if (more) 1 else 0) or (if (drops.isNotEmpty()) 2 else 0)).toByte(), msgs.size.toByte())
        for (m in msgs) { val u = m.toByteArray(); b += byteArrayOf((u.size and 0xFF).toByte(), (u.size shr 8).toByte()) + u }
        if (drops.isNotEmpty()) { b += byteArrayOf(drops.size.toByte()); for ((id, why) in drops) b += id.unhex() + byteArrayOf(why.toByte()) }
        return b
    }

    /** The pretend KEY's side of one request: open it with the bunker key, answer as the firmware would. */
    private fun keyAnswers(requestJson: String, signWith: ByteArray = ownerSecret, tamper: (String) -> String = { it }, from: ByteArray = bunkerSecret, to: String = clientPub): String {
        val ev = LinkEvent.fromJson(requestJson)!!
        assertTrue(ev.signatureHolds); assertEquals(24133, ev.kind)
        val ck = Nip44.conversationKey(bunkerSecret, ev.pubkey.unhex())!!
        val d = MiniJson.obj(Nip44.decrypt(ev.content, ck))!!
        val id = d["id"] as String
        @Suppress("UNCHECKED_CAST") val params = d["params"] as List<String>
        val result = when (d["method"]) {
            "connect" -> "ack"
            "get_public_key" -> owner
            "sign_event" -> {
                val u = Nip46Client.unsigned(params[0])!!
                LinkEvent.signed(signWith, u.createdAt, u.kind, u.tags, tamper(u.content), aux)!!.json
            }
            else -> null
        }
        val plain = if (result == null) "{\"id\":\"$id\",\"result\":null,\"error\":\"no\"}" else "{\"id\":\"$id\",\"result\":${LinkEvent.quote(result)},\"error\":null}"
        val reply = LinkEvent.signed(from, 1_800_000_001, 24133, listOf(listOf("p", to)), Nip44.encrypt(plain, Nip44.conversationKey(from, ev.pubkey.unhex())!!, nonce), aux)!!
        return "[\"EVENT\"," + reply.json + "]"
    }

    // ---- BUNKER_MINT

    @Test fun theNameTheKeyShows() {
        assertEquals("Amethyst", String(SignerMint.label("Amethyst", "com.vitorpamplona.amethyst")))
        assertEquals("A very long app name th", String(SignerMint.label("A very long app name that goes on", "x.y")))
        assertEquals("My App", String(SignerMint.label("  My \n  App ", "x.y")))
        // No letter or digit the KEY can show: the package name, its end kept.
        assertEquals("torpamplona.amethyst.zz", String(SignerMint.label("\u7d2b\u6c34\u6676", "com.vitorpamplona.amethyst.zz")))
        assertEquals("app", String(SignerMint.label("", "")))
        assertArrayEquals(byteArrayOf(3) + "abc".toByteArray(), SignerMint.mintBody("abc".toByteArray()))
    }

    @Test fun theMintResultIsReadExactly() {
        val key = ByteArray(32) { 0x5A }
        val secret = "0123456789abcdef0123456789abcdef"
        val ok = SignerMint.parseResult(byteArrayOf(1) + key + secret.toByteArray()) as SignerMint.Result.Allowed
        assertEquals(key.hex(), ok.bunkerKey); assertEquals(secret, ok.secret)
        assertEquals(SignerMint.Result.Asking(true), SignerMint.parseResult(byteArrayOf(0, 1)))
        assertEquals(SignerMint.Result.Asking(false), SignerMint.parseResult(byteArrayOf(0, 0)))
        assertTrue(SignerMint.parseResult(byteArrayOf(2)) is SignerMint.Result.Declined)
        assertTrue(SignerMint.parseResult(byteArrayOf(3)) is SignerMint.Result.TimedOut)
        assertTrue(SignerMint.parseResult(byteArrayOf(4)) is SignerMint.Result.Nothing)
        assertNull(SignerMint.parseResult(ByteArray(0)))
        assertNull(SignerMint.parseResult(byteArrayOf(1) + key + secret.dropLast(1).toByteArray()))          // short
        assertNull(SignerMint.parseResult(byteArrayOf(1) + key + secret.uppercase().toByteArray()))          // not lower-case hex
        assertNull(SignerMint.parseResult(byteArrayOf(0)))                                                    // asking, no "shown"
        assertNull(SignerMint.parseResult(byteArrayOf(2, 0)))                                                 // bytes left over
        assertTrue(SignerMint.R_RESULT in AppChannel.encrypted)
    }

    @Test fun mintAsksThenCollectsOnce() = runBlocking {
        val cmds = ArrayList<Int>(); val shown = ArrayList<Boolean>()
        var polls = 0
        val got = SignerMint.mint({ cmd, body ->
            cmds.add(cmd)
            if (cmd == SignerMint.C_MINT) { assertArrayEquals(SignerMint.mintBody("Example".toByteArray()), body); ack(0xB1, byteArrayOf(0)) }
            else when (++polls) { 1 -> ack(0xC8, byteArrayOf(0, 0)); 2 -> ack(0xC8, byteArrayOf(0, 1)); else -> ack(0xC8, byteArrayOf(1) + ByteArray(32) { 3 } + "ab".repeat(16).toByteArray()) }
        }, "Example".toByteArray(), { shown.add(it) }, pollMs = 1)
        assertEquals(listOf(0x5C, 0x5D, 0x5D, 0x5D), cmds)
        assertEquals(listOf(true, false, true), shown)
        assertEquals("03".repeat(32), got.bunkerKey); assertEquals("ab".repeat(16), got.secret)
    }

    private fun mintFails(first: AppChannel.Answer, then: AppChannel.Answer? = null): String = runBlocking {
        try { SignerMint.mint({ cmd, _ -> if (cmd == SignerMint.C_MINT) first else then!! }, "x".toByteArray(), pollMs = 1); "" } catch (e: KeyFailure) { e.text }
    }

    @Test fun mintSaysWhyNot() {
        assertEquals(SignerMint.OLD_FIRMWARE, mintFails(ack(0xBF, byteArrayOf(0x07))))                 // a KEY before 11jg
        assertEquals(SignerMint.OLD_FIRMWARE, mintFails(ack(0xB1, byteArrayOf(0x07))))
        assertTrue(mintFails(ack(0xBF, byteArrayOf(0x05))).contains("locked"))
        assertTrue(mintFails(ack(0xBF, byteArrayOf(0x04))).contains("Bluetooth mode"))
        assertTrue(mintFails(ack(0xB1, byteArrayOf(0x0C))).contains("16 apps"))
        assertTrue(mintFails(ack(0xB1, byteArrayOf(0x06))).contains("15 seconds"))
        assertTrue(mintFails(ack(0xB1, byteArrayOf(0)), ack(0xC8, byteArrayOf(2))).contains("DECLINE"))
        assertTrue(mintFails(ack(0xB1, byteArrayOf(0)), ack(0xC8, byteArrayOf(3))).contains("in time"))
        assertTrue(mintFails(ack(0xB1, byteArrayOf(0)), ack(0xC8, byteArrayOf(4))).contains("no answer waiting"))
        assertTrue(mintFails(ack(0xB1, byteArrayOf(0)), ack(0xC8, byteArrayOf(9))).contains("couldn't be read"))
    }

    @Test fun revoke() = runBlocking {
        assertTrue(SignerMint.revoke({ cmd, body -> assertEquals(0x5E, cmd); assertEquals(32, body.size); ack(0xB1, byteArrayOf(0)) }, clientPub.unhex()))
        assertFalse(SignerMint.revoke({ _, _ -> ack(0xB1, byteArrayOf(3)) }, clientPub.unhex()))
        try { SignerMint.revoke({ _, _ -> ack(0xBF, byteArrayOf(0x07)) }, clientPub.unhex()); fail() } catch (e: KeyFailure) { assertEquals(SignerMint.OLD_FIRMWARE, e.text) }
    }

    // ---- the NIP-46 client

    @Test fun aRequestIsSealedToTheBunkerKeyAndSignedByTheClient() {
        val ev = Nip46Client.request(clientSecret, bunkerKey, "r1", "connect", listOf(bunkerKey, "s\"ecret"), 1_800_000_000, nonce, aux)!!
        assertEquals(24133, ev.kind); assertEquals(clientPub, ev.pubkey); assertTrue(ev.signatureHolds)
        assertEquals(listOf(listOf("p", bunkerKey)), ev.tags)
        val d = MiniJson.obj(Nip44.decrypt(ev.content, Nip44.conversationKey(bunkerSecret, clientPub.unhex())!!))!!
        assertEquals("r1", d["id"]); assertEquals("connect", d["method"]); assertEquals(listOf(bunkerKey, "s\"ecret"), d["params"])
        assertNull(Nip46Client.request(clientSecret, "zz", "r1", "ping", emptyList(), 1, nonce, aux))
    }

    @Test fun aReplyIsOpenedOnlyFromThisAppsBunkerKeyToThisClient() {
        val req = Nip46Client.request(clientSecret, bunkerKey, "r2", "get_public_key", emptyList(), 1_800_000_000, nonce, aux)!!
        val good = keyAnswers(req.json)
        assertEquals(Nip46Client.Reply("r2", owner, null), Nip46Client.open(good, clientSecret, bunkerKey))
        // the same reply, with a relay's subscription id in front
        assertNotNull(Nip46Client.open(good.replace("[\"EVENT\",", "[\"EVENT\",\"sub\","), clientSecret, bunkerKey))
        // signed by another key (the owner's, not this app's bunker key): not ours
        assertNull(Nip46Client.open(keyAnswers(req.json, from = ownerSecret), clientSecret, bunkerKey))
        // addressed to another client
        assertNull(Nip46Client.open(keyAnswers(req.json, to = owner), clientSecret, bunkerKey))
        // a changed byte breaks the signature
        assertNull(Nip46Client.open(good.replaceFirst("\"created_at\":1800000001", "\"created_at\":1800000002"), clientSecret, bunkerKey))
        assertNull(Nip46Client.open("not json", clientSecret, bunkerKey))
        assertNull(Nip46Client.open("{\"kind\":24133}", clientSecret, bunkerKey))
    }

    @Test fun anErrorReplyIsRead() {
        val req = Nip46Client.request(clientSecret, bunkerKey, "r3", "nip17_unwrap", listOf("x"), 1_800_000_000, nonce, aux)!!
        assertEquals(Nip46Client.Reply("r3", null, "no"), Nip46Client.open(keyAnswers(req.json), clientSecret, bunkerKey))
    }

    @Test fun aLongReplyInNip04IsRead() {
        // The KEY falls back to NIP-04 past NIP-44's 65535 bytes.
        val key = SchnorrEC.sharedX(bunkerSecret, clientPub.unhex())!!
        val iv = ByteArray(16) { 5 }
        val c = javax.crypto.Cipher.getInstance("AES/CBC/PKCS5Padding")
        c.init(javax.crypto.Cipher.ENCRYPT_MODE, javax.crypto.spec.SecretKeySpec(key, "AES"), javax.crypto.spec.IvParameterSpec(iv))
        val b64 = java.util.Base64.getEncoder()
        val content = b64.encodeToString(c.doFinal("{\"id\":\"r4\",\"result\":\"ack\",\"error\":null}".toByteArray())) + "?iv=" + b64.encodeToString(iv)
        val reply = LinkEvent.signed(bunkerSecret, 1_800_000_001, 24133, listOf(listOf("p", clientPub)), content, aux)!!
        assertEquals(Nip46Client.Reply("r4", "ack", null), Nip46Client.open("[\"EVENT\"," + reply.json + "]", clientSecret, bunkerKey))
    }

    private fun call(event: LinkEvent, id: String, deadline: Long = 4000, answers: (Int, ByteArray, Int) -> AppChannel.Answer): Pair<Nip46Client.Reply?, String?> = runBlocking {
        var n = 0
        try { Nip46Client.call({ cmd, body -> answers(cmd, body, n++) }, event, id, { Nip46Client.open(it, clientSecret, bunkerKey) }, System.currentTimeMillis() + deadline, pollMs = 5) to null }
        catch (e: KeyFailure) { null to e.text }
    }

    @Test fun aCallSendsOnceThenPollsUntilItsOwnReply() {
        val req = Nip46Client.request(clientSecret, bunkerKey, "r5", "get_public_key", emptyList(), 1_800_000_000, nonce, aux)!!
        val other = Nip46Client.request(clientSecret, bunkerKey, "other", "get_public_key", emptyList(), 1_800_000_000, nonce, aux)!!
        val cmds = ArrayList<Int>()
        val (r, err) = call(req, "r5") { cmd, body, n ->
            cmds.add(cmd)
            when (n) {
                0 -> { assertEquals(req.json, String(body)); ack(0xB9, replies(true, emptyList())) }
                1 -> ack(0xB9, replies(true, listOf(keyAnswers(other.json))))        // a reply to another request of ours: not taken for this one
                else -> ack(0xB9, replies(false, listOf(keyAnswers(req.json))))
            }
        }
        assertNull(err); assertEquals(owner, r!!.result)
        assertEquals(listOf(0x3B, 0x3C, 0x3C), cmds)
    }

    @Test fun aCallSaysWhyNot() {
        val req = Nip46Client.request(clientSecret, bunkerKey, "r6", "sign_event", listOf("{}"), 1_800_000_000, nonce, aux)!!
        assertTrue(call(req, "r6") { _, _, _ -> ack(0xBF, byteArrayOf(0x05)) }.second!!.contains("locked"))
        assertTrue(call(req, "r6") { _, _, _ -> ack(0xBF, byteArrayOf(0x04)) }.second!!.contains("Bluetooth mode"))
        // dropped as unpaired: the KEY no longer knows this app
        assertTrue(call(req, "r6") { _, _, _ -> ack(0xB9, replies(false, emptyList(), listOf(req.id.take(16) to 1))) }.second!!.contains("no longer knows this app"))
        // somebody else's drop is not ours
        assertTrue(call(req, "r6") { _, _, _ -> ack(0xB9, replies(false, emptyList(), listOf("00".repeat(8) to 1))) }.second!!.contains("gave no answer"))
        // the KEY keeps saying more and never answers: the time limit
        assertTrue(call(req, "r6", deadline = 200) { _, _, _ -> ack(0xB9, replies(true, emptyList())) }.second!!.contains("in time"))
        // an answer that cannot be read
        assertTrue(call(req, "r6") { _, _, _ -> ack(0xB9, byteArrayOf(0, 1, 9)) }.second!!.contains("couldn't be read"))
    }

    @Test fun aBusyKeyIsAskedAgainWithTheSameRequest() {
        val req = Nip46Client.request(clientSecret, bunkerKey, "r7", "get_public_key", emptyList(), 1_800_000_000, nonce, aux)!!
        val cmds = ArrayList<Int>()
        val (r, _) = call(req, "r7", deadline = 6000) { cmd, _, n -> cmds.add(cmd); if (n == 0) ack(0xBF, byteArrayOf(0x06)) else ack(0xB9, replies(false, listOf(keyAnswers(req.json)))) }
        assertEquals(owner, r!!.result); assertEquals(listOf(0x3B, 0x3B), cmds)
    }

    // ---- sign_event: what comes back is checked

    private val note = "{\"kind\":1,\"content\":\"hello \\\"world\\\"\\n\",\"tags\":[[\"t\",\"x\"]],\"created_at\":1800000000,\"pubkey\":\"$owner\",\"id\":\"junk\",\"sig\":\"junk\"}"

    @Test fun theEventAskedForIsReadAndWhatItCarriesIsNotTrusted() {
        val u = Nip46Client.unsigned(note)!!
        assertEquals(1, u.kind); assertEquals("hello \"world\"\n", u.content); assertEquals(listOf(listOf("t", "x")), u.tags); assertEquals(owner, u.pubkey)
        val forKey = MiniJson.obj(u.json(owner))!!
        assertEquals(setOf("kind", "content", "tags", "created_at", "pubkey"), forKey.keys)          // no id, no sig
        assertNull(Nip46Client.unsigned("{\"kind\":1,\"content\":\"x\"}"))                           // no time
        assertNull(Nip46Client.unsigned("{\"kind\":1.5,\"content\":\"x\",\"created_at\":1}"))
        assertNull(Nip46Client.unsigned("{\"kind\":1,\"content\":\"x\",\"created_at\":1,\"tags\":[[1]]}"))
        assertNull(Nip46Client.unsigned("[]"))
    }

    @Test fun aSignedEventPassesOnlyIfItIsTheOwnersSignatureOverWhatWasAsked() {
        val u = Nip46Client.unsigned(note)!!
        val good = LinkEvent.signed(ownerSecret, u.createdAt, u.kind, u.tags, u.content, aux)!!
        val ev = Nip46Client.signed(u, good.json, owner)!!
        assertEquals(good.id, ev.id); assertEquals(good.sig, ev.sig); assertTrue(ev.signatureHolds); assertEquals(owner, ev.pubkey)
        // other content, validly signed by the owner: refused
        assertNull(Nip46Client.signed(u, LinkEvent.signed(ownerSecret, u.createdAt, u.kind, u.tags, u.content + "!", aux)!!.json, owner))
        // another kind, another time, other tags
        assertNull(Nip46Client.signed(u, LinkEvent.signed(ownerSecret, u.createdAt, 4, u.tags, u.content, aux)!!.json, owner))
        assertNull(Nip46Client.signed(u, LinkEvent.signed(ownerSecret, u.createdAt + 1, u.kind, u.tags, u.content, aux)!!.json, owner))
        assertNull(Nip46Client.signed(u, LinkEvent.signed(ownerSecret, u.createdAt, u.kind, emptyList(), u.content, aux)!!.json, owner))
        // the right event signed by another key
        assertNull(Nip46Client.signed(u, LinkEvent.signed(bunkerSecret, u.createdAt, u.kind, u.tags, u.content, aux)!!.json, owner))
        // the right id and pubkey with a signature that does not hold
        assertNull(Nip46Client.signed(u, good.json.replace(good.sig!!, "00".repeat(64)), owner))
        // no signature at all, and not an event
        assertNull(Nip46Client.signed(u, LinkEvent.rumor(owner, u.createdAt, u.kind, u.tags, u.content).json, owner))
        assertNull(Nip46Client.signed(u, "null", owner))
    }

    @Test fun theWholeRoundAgainstThePretendKey() = runBlocking {
        // mint, connect with the one-time secret, get_public_key, sign_event: as the sheet does it.
        val secret = "0f".repeat(16)
        val sent = ArrayList<String>()
        val caller: suspend (Int, ByteArray) -> AppChannel.Answer = { cmd, body ->
            when (cmd) {
                SignerMint.C_MINT -> ack(0xB1, byteArrayOf(0))
                SignerMint.C_RESULT -> ack(0xC8, byteArrayOf(1) + bunkerKey.unhex() + secret.toByteArray())
                AppChannel.C_NIP46 -> { sent.add(String(body)); ack(0xB9, replies(true, emptyList())) }
                else -> ack(0xB9, replies(false, listOf(keyAnswers(sent.last()))))
            }
        }
        val link = SignerMint.mint(caller, SignerMint.label("Example", "com.example.client"), pollMs = 1)
        suspend fun ask(id: String, method: String, params: List<String>): Nip46Client.Reply {
            val ev = Nip46Client.request(clientSecret, link.bunkerKey, id, method, params, 1_800_000_000, nonce, aux)!!
            return Nip46Client.call(caller, ev, id, { Nip46Client.open(it, clientSecret, link.bunkerKey) }, System.currentTimeMillis() + 4000, pollMs = 2)
        }
        assertEquals("ack", ask("c", "connect", listOf(link.bunkerKey, link.secret)).result)
        assertEquals(owner, ask("g", "get_public_key", emptyList()).result)
        val u = Nip46Client.unsigned(note)!!
        val ev = Nip46Client.signed(u, ask("s", "sign_event", listOf(u.json(owner))).result!!, owner)!!
        assertTrue(ev.signatureHolds); assertEquals(u.content, ev.content)
        // the connect carried the secret inside the sealed part only
        assertFalse(sent.any { it.contains(secret) })
    }

    // ---- several requests in flight (the content providers)

    @Test fun theBusGivesEachReplyToItsOwnRequest() = runBlocking {
        val sent = java.util.Collections.synchronizedList(ArrayList<String>())
        val strays = java.util.Collections.synchronizedList(ArrayList<String>())
        val foreign = "[\"EVENT\"," + LinkEvent.signed(ownerSecret, 1, 24133, listOf(listOf("p", owner)), "x", aux)!!.json + "]"
        var polls = 0
        val bus = Nip46Bus({ cmd, body ->
            if (cmd == AppChannel.C_NIP46) { sent.add(String(body)); ack(0xB9, replies(true, emptyList())) }
            else if (sent.size < 2) ack(0xB9, replies(true, emptyList()))
            else when (++polls) {
                // the answers come back in the other order, with another client's reply between them
                1 -> ack(0xB9, replies(true, listOf(keyAnswers(sent[1]), foreign)))
                else -> ack(0xB9, replies(false, if (polls == 2) listOf(keyAnswers(sent[0])) else emptyList()))
            }
        }, this, { strays.add(it) }, pollMs = 5)
        val a = async { bus.call(clientSecret, bunkerKey, "a", "get_public_key", emptyList(), 1_800_000_000, nonce, aux, 4000) }
        kotlinx.coroutines.delay(20)
        val b = async { bus.call(clientSecret, bunkerKey, "b", "nip17_unwrap", listOf("x"), 1_800_000_000, nonce, aux, 4000) }
        assertEquals(Nip46Client.Reply("a", owner, null), a.await())
        assertEquals(Nip46Client.Reply("b", null, "no"), b.await())
        assertEquals(listOf(foreign), strays)
        assertEquals(0, bus.waiting)
    }

    private fun busFails(timeout: Long = 3000, answers: (Int, Int) -> AppChannel.Answer): Exception? = runBlocking {
        var n = 0
        val bus = Nip46Bus({ cmd, _ -> answers(cmd, n++) }, this, pollMs = 5)
        try { bus.call(clientSecret, bunkerKey, "x", "sign_event", listOf("{}"), 1_800_000_000, nonce, aux, timeout); null } catch (e: KeyFailure) { e }
    }

    @Test fun theBusTellsAKeyThatIsAwayFromARequestThatFailed() {
        assertTrue(busFails { _, _ -> ack(0xBF, byteArrayOf(0x05)) } is KeyAway)                    // locked
        assertTrue(busFails { _, _ -> ack(0xBF, byteArrayOf(0x04)) } is KeyAway)                    // another mode
        // locked while a request waits: the poll says so, and the request ends as away
        assertTrue(busFails { cmd, _ -> if (cmd == AppChannel.C_NIP46) ack(0xB9, replies(true, emptyList())) else ack(0xBF, byteArrayOf(0x05)) } is KeyAway)
        // never answered: this request's failure, not the KEY being away
        val late = busFails(timeout = 150) { _, _ -> ack(0xB9, replies(true, emptyList())) }
        assertTrue(late != null && late !is KeyAway && late.message!!.contains("in time"))
        // dropped by the KEY
        val req = Nip46Client.request(clientSecret, bunkerKey, "x", "sign_event", listOf("{}"), 1_800_000_000, nonce, aux)!!
        val drop = busFails { _, _ -> ack(0xB9, replies(false, emptyList(), listOf(req.id.take(16) to 5))) }
        assertTrue(drop != null && drop !is KeyAway && drop.message!!.contains("limiting"))
    }

    @Test fun theBusSendsAgainWhenTheKeyIsBusy() = runBlocking {
        val cmds = ArrayList<Int>()
        var sent = ""
        val bus = Nip46Bus({ cmd, body ->
            cmds.add(cmd)
            if (cmd == AppChannel.C_NIP46) { if (cmds.size == 1) ack(0xBF, byteArrayOf(0x06)) else { sent = String(body); ack(0xB9, replies(true, emptyList())) } }
            else ack(0xB9, replies(false, listOf(keyAnswers(sent))))
        }, this, pollMs = 5)
        assertEquals(owner, bus.call(clientSecret, bunkerKey, "g", "get_public_key", emptyList(), 1_800_000_000, nonce, aux, 6000).result)
        assertEquals(listOf(0x3B, 0x3B, 0x3C), cmds)
    }

    @Test fun whatAnAppSignsByItself() {
        for (k in listOf(1, 7, 6, 0, 3, 9734)) assertFalse(Nip55.asksByItself(k))
        for (k in listOf(22242, 24242, 27235, 10002, 31234, 30078)) assertTrue(Nip55.asksByItself(k))
    }

    // ---- one signature at a time (the review of run 140)

    /** Times here are a tenth of the real ones: the KEY takes 140 ms a signature, the limit from a
     *  request's turn is 500 ms. */
    private fun twenty(maxQuiet: Int): List<SignTurns.Answer<Int>?> = runBlocking(kotlinx.coroutines.Dispatchers.Default) {
        val turns = SignTurns(this, maxQuiet)
        var atOnce = 0; var most = 0
        val lock = Any()
        (0 until 20).map { n ->
            // twenty relay sign-ins at the same moment, as when the app comes up
            val job = turns.start(quiet = true) {
                synchronized(lock) { atOnce++; most = maxOf(most, atOnce) }
                kotlinx.coroutines.delay(140)
                synchronized(lock) { atOnce-- }
                n
            }
            async { job?.let { turns.answer(it, askingMs = 500, queueMs = 4000) } }
        }.map { it.await() }.also { assertEquals("the KEY is given one at a time", 1, most) }
    }

    @Test fun twentyRelaySignInsAtOnceNeverOpenAPage() {
        // With room for all twenty: every one is signed, though the last waited 2.7 s (27 s on a KEY) for its turn.
        val all = twenty(maxQuiet = 20)
        assertEquals(20, all.size)
        for ((n, a) in all.withIndex()) assertEquals(n, (a as SignTurns.Answer.Done).result.getOrNull())
        // As built (ten at most): the first ten are signed, the rest refused at once. None is "asking" (null).
        val ten = twenty(maxQuiet = 10)
        assertEquals(10, ten.count { it is SignTurns.Answer.Done })
        assertEquals(10, ten.count { it == null })
        assertTrue(ten.none { it is SignTurns.Answer.Asking })
    }

    @Test fun theTimeLimitCountsFromTheRequestsOwnTurn() = runBlocking(kotlinx.coroutines.Dispatchers.Default) {
        val turns = SignTurns(this)
        // one ahead that takes 400 ms; ours takes 300 ms: 700 ms from the call, past the 500 ms limit, but within it from its turn
        val first = turns.start(quiet = false) { kotlinx.coroutines.delay(400); "first" }!!
        val ours = turns.start(quiet = false) { kotlinx.coroutines.delay(300); "ours" }!!
        val a = turns.answer(ours, askingMs = 500, queueMs = 4000)
        assertEquals("ours", (a as SignTurns.Answer.Done).result.getOrNull())
        assertEquals("first", first.result.await())
    }

    @Test fun aKeyThatIsAskingOpensThePageOnlyForWhatAPersonDid() = runBlocking(kotlinx.coroutines.Dispatchers.Default) {
        val turns = SignTurns(this)
        val note = turns.start(quiet = false) { kotlinx.coroutines.delay(600); "note" }!!
        assertTrue(turns.answer(note, askingMs = 200, queueMs = 2000) is SignTurns.Answer.Asking)
        assertEquals("note", note.result.await())                 // the request goes on: the sheet joins it
        val relay = turns.start(quiet = true) { kotlinx.coroutines.delay(600); "relay" }!!
        assertTrue(turns.answer(relay, askingMs = 200, queueMs = 2000) is SignTurns.Answer.Refuse)
        relay.result.await()
        assertEquals(0, turns.quietWaiting)
    }

    @Test fun whatAPersonDidGoesAheadOfWhatTheAppSignsByItself() = runBlocking(kotlinx.coroutines.Dispatchers.Default) {
        val turns = SignTurns(this)
        val order = java.util.Collections.synchronizedList(ArrayList<String>())
        val jobs = ArrayList<SignTurns.Job<Boolean>>()
        jobs.add(turns.start(quiet = true) { kotlinx.coroutines.delay(100); order.add("relay 1") }!!)
        kotlinx.coroutines.delay(20)
        jobs.add(turns.start(quiet = true) { order.add("relay 2") }!!)
        jobs.add(turns.start(quiet = true) { order.add("relay 3") }!!)
        jobs.add(turns.start(quiet = false) { order.add("note") }!!)
        jobs.forEach { it.result.await() }
        assertEquals(listOf("relay 1", "note", "relay 2", "relay 3"), order)
    }

    @Test fun aFailureGivesTheTurnUp() = runBlocking(kotlinx.coroutines.Dispatchers.Default) {
        val turns = SignTurns(kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default))
        val bad = turns.start<String>(quiet = true) { throw KeyAway("locked") }!!
        val a = turns.answer(bad, askingMs = 500, queueMs = 2000)
        assertTrue((a as SignTurns.Answer.Done).result.exceptionOrNull() is KeyAway)
        val next = turns.start(quiet = true) { "ok" }!!
        assertEquals("ok", (turns.answer(next, askingMs = 500, queueMs = 2000) as SignTurns.Answer.Done).result.getOrNull())
        assertEquals(0, turns.quietWaiting)
    }

    // ---- NIP-55: who asked, and whether to go on

    private val caller = Nip55.Caller("com.example.client", cert)
    private fun req(type: String, payload: String = "", user: String? = null) = Nip55.Request(type, payload, "1", user, null)

    @Test fun offOrNobodyAskingIsRefused() {
        assertEquals(Nip55.Verdict.Refuse(Nip55.OFF), Nip55.decide(req("get_public_key"), caller, listOf(app), on = false))
        assertEquals(Nip55.Verdict.Refuse(Nip55.NO_CALLER), Nip55.decide(req("get_public_key"), null, listOf(app), on = true))
        assertEquals(Nip55.Verdict.Refuse(Nip55.NO_CALLER), Nip55.decide(req("sign_event", note), Nip55.Caller("", cert), listOf(app), on = true))
        assertEquals(Nip55.Verdict.Refuse(Nip55.NO_CALLER), Nip55.decide(req("sign_event", note), Nip55.Caller("com.example.client", ""), listOf(app), on = true))
    }

    @Test fun anAppIsKnownByPackageAndCertificate() {
        assertEquals(Nip55.Verdict.Known(app), Nip55.decide(req("get_public_key"), caller, listOf(app), on = true))
        assertEquals(Nip55.Verdict.Pair(caller, false), Nip55.decide(req("get_public_key"), caller, emptyList(), on = true))
        // the same package signed with another certificate asks again, and cannot sign meanwhile
        val other = Nip55.Caller("com.example.client", "cd".repeat(32))
        assertEquals(Nip55.Verdict.Pair(other, true), Nip55.decide(req("get_public_key"), other, listOf(app), on = true))
        assertEquals(Nip55.Verdict.Refuse(Nip55.NOT_ALLOWED), Nip55.decide(req("sign_event", note, owner), other, listOf(app), on = true))
        // another package with the same certificate is another app
        assertEquals(Nip55.Verdict.Refuse(Nip55.NOT_ALLOWED), Nip55.decide(req("sign_event", note, owner), Nip55.Caller("com.example.other", cert), listOf(app), on = true))
    }

    @Test fun onlyTheKeysOwnAccountIsSignedFor() {
        assertTrue(Nip55.decide(req("sign_event", note, owner), caller, listOf(app), on = true) is Nip55.Verdict.Sign)
        assertTrue(Nip55.decide(req("sign_event", note, owner.uppercase()), caller, listOf(app), on = true) is Nip55.Verdict.Sign)
        assertTrue(Nip55.decide(req("sign_event", note, VaultLink.npub(owner.unhex())), caller, listOf(app), on = true) is Nip55.Verdict.Sign)
        assertEquals(Nip55.Verdict.Refuse(Nip55.OTHER_USER), Nip55.decide(req("sign_event", note, bunkerKey), caller, listOf(app), on = true))
        assertEquals(Nip55.Verdict.Refuse(Nip55.OTHER_USER), Nip55.decide(req("sign_event", note, VaultLink.npub(bunkerKey.unhex())), caller, listOf(app), on = true))
        // an event that names another author is refused whatever current_user says
        assertEquals(Nip55.Verdict.Refuse(Nip55.OTHER_USER), Nip55.decide(req("sign_event", note.replace(owner, bunkerKey), owner), caller, listOf(app), on = true))
        assertEquals(Nip55.Verdict.Refuse(Nip55.BAD_EVENT), Nip55.decide(req("sign_event", "{", owner), caller, listOf(app), on = true))
    }

    @Test fun whatIsNotBuiltIsRefusedNotGuessed() {
        for (t in listOf("nip04_encrypt", "nip04_decrypt", "nip44_encrypt", "nip44_decrypt", "decrypt_zap_event", "something_new"))
            assertEquals(Nip55.Verdict.Refuse(Nip55.NOT_YET), Nip55.decide(req(t, "x", owner), caller, listOf(app), on = true))
    }

    @Test fun permissionsAreOnlyLinesToShow() {
        assertEquals(listOf("Sign events of kind 22242", "Read your messages", "Sign events"),
            Nip55.permissionLines("[{\"type\":\"sign_event\",\"kind\":22242},{\"type\":\"nip44_decrypt\"},{\"type\":\"nip04_decrypt\"},{\"type\":\"sign_event\"},{\"type\":\"unknown\"},7]"))
        assertEquals(emptyList<String>(), Nip55.permissionLines(null))
        assertEquals(emptyList<String>(), Nip55.permissionLines("{\"type\":\"sign_event\"}"))
        assertEquals(emptyList<String>(), Nip55.permissionLines("[" .repeat(100)))
    }

    @Test fun theListOfAppsIsKeptAndReadBack() {
        val two = listOf(app, app.copy(pkg = "b.c", name = "Quote \" name", added = 5))
        assertEquals(two, SignerApp.list(SignerApp.listJson(two)))
        assertEquals(clientPub, app.clientPub)
        assertEquals(emptyList<SignerApp>(), SignerApp.list(""))
        assertEquals(emptyList<SignerApp>(), SignerApp.list("{\"apps\":[{\"pkg\":\"a\",\"cert\":\"short\",\"client\":\"x\",\"bunker\":\"y\",\"owner\":\"z\"}]}"))
    }

    @Test fun aBatchOfAnswers() {
        val j = Nip55.resultsJson(listOf(Nip55.Answer("io.favillakey.app", "7", "sig", "{\"a\":1}"), Nip55.Answer("io.favillakey.app", null, owner, null)))
        @Suppress("UNCHECKED_CAST") val rows = MiniJson.obj("{\"r\":$j}")!!["r"] as List<Map<String, Any?>>
        assertEquals("sig", rows[0]["result"]); assertEquals("sig", rows[0]["signature"]); assertEquals("7", rows[0]["id"]); assertEquals("{\"a\":1}", rows[0]["event"])
        assertEquals(owner, rows[1]["result"]); assertFalse(rows[1].containsKey("event"))
    }

    @Test fun kindsAreNamedWithoutTheirContent() {
        assertEquals("a note", Nip55.kindName(1)); assertEquals("a relay sign-in", Nip55.kindName(22242)); assertEquals("an event of kind 31", Nip55.kindName(31))
    }
}
