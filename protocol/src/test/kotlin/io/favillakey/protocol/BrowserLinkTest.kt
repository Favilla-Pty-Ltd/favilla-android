// BrowserLinkTest.kt - the browser link (firmware issue #136) held to the
// extension's own vectors: browser_link_vectors.json is the firmware's
// extension/link_vectors.json, the same file as the iPhone app's. Test keys
// only. Mirrors browserLinkChecks in the iPhone app's btctests/main.swift.
package io.favillakey.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserLinkTest {
    private val V: Map<String, Any?> by lazy { MiniJson.obj(javaClass.getResource("/browser_link_vectors.json")!!.readText())!! }
    @Suppress("UNCHECKED_CAST") private fun m(k: String) = V[k] as Map<String, Any?>
    @Suppress("UNCHECKED_CAST") private fun keys() = V["keys"] as Map<String, String>
    private fun num(v: Any?): Long = (v as Double).toLong()
    private val uri: String get() = m("qr")["uri"] as String
    private val now: Long get() = num(m("qr")["now"])
    private val phoneSk: ByteArray get() = keys()["phone_sk"]!!.unhex()
    private val sessionSk: ByteArray get() = keys()["session_sk"]!!.unhex()
    private fun event(k: String): LinkEvent = LinkEvent.fromMap(@Suppress("UNCHECKED_CAST") (m(k)["event"] as Map<String, Any?>))!!

    @Test fun keysFromSecrets() {
        for (who in listOf("browser", "session", "phone"))
            assertEquals(who, keys()["${who}_pk"], SchnorrEC.xonly(keys()["${who}_sk"]!!.unhex())!!.hex())
    }

    @Test @Suppress("UNCHECKED_CAST") fun readsTheQr() {
        val f = BrowserLink.readQr(uri, now)
        val want = m("qr")["fields"] as Map<String, Any?>
        assertEquals(num(want["op"]).toInt(), f.op)
        assertEquals(want["b"], f.b.hex()); assertEquals(want["e"], f.e.hex())
        assertEquals(num(want["t"]), f.t)
        assertEquals(want["relays"], f.relays)
        assertEquals(want["name"], f.name); assertEquals(want["site"], f.site); assertEquals(want["user"], f.user)
        assertEquals(m("qr")["digest"], BrowserLink.digest(f).hex())
        assertEquals(listOf("wss://nos.lol", "wss://relay.damus.io"), f.relayUrls)
        // the edges of its two minutes
        assertNotNull(BrowserLink.readQr(uri, f.t + 120)); assertNotNull(BrowserLink.readQr(uri, f.t - 30))
        assertEquals("expired", refusal(uri, f.t + 121)); assertEquals("from the future", refusal(uri, f.t - 31))
    }

    /** The extension's own signature over the QR, byte for byte (its aux is in the vectors). */
    @Test fun theQrSignatureIsTheBrowserKeys() {
        val f = BrowserLink.readQr(uri, now)
        val g = BrowserLink.unb64url(uri.substringAfter("&g="))!!
        assertEquals(g.hex(), SchnorrEC.schnorrSign(keys()["browser_sk"]!!.unhex(), BrowserLink.digest(f), (m("qr")["sign_aux"] as String).unhex())!!.hex())
    }

    private fun refusal(u: String, at: Long): String? = try { BrowserLink.readQr(u, at); null } catch (e: BrowserLink.Refused) { e.why }

    // The camera form (firmware issue #144): the same fields behind the web prefix, and no other address.
    @Test @Suppress("UNCHECKED_CAST") fun theCameraFormReadsTheSameAndNoOtherAddressDoes() {
        val rest = uri.substring(BrowserLink.PREFIX.length)
        val a = BrowserLink.readQr(uri, now); val w = BrowserLink.readQr(BrowserLink.WEB_PREFIX + rest, now)
        assertEquals(BrowserLink.digest(a).hex(), BrowserLink.digest(w).hex())      // the digest covers every field
        assertEquals(listOf(a.op, a.t, a.relays, a.name, a.site, a.user, a.b.hex(), a.e.hex()), listOf(w.op, w.t, w.relays, w.name, w.site, w.user, w.b.hex(), w.e.hex()))
        for (p in listOf("http://favillakey.io/link/#", "https://www.favillakey.io/link/#", "https://favillakey.io.evil.example/link/#", "https://favillakey.io/link/?",
                         "https://favillakey.io/link#", " https://favillakey.io/link/#", "HTTPS://favillakey.io/link/#", "https://favillakey.io/link/?x=1#"))
            assertEquals(p, "not a link QR", refusal(p + rest, now))
        for (row in V["qr_refused"] as List<List<Any?>>) {
            val u = row[1] as String
            if (!u.startsWith(BrowserLink.PREFIX)) continue
            val why = refusal(u, num(row[2]))
            assertNotNull(why)
            assertEquals("camera form: ${row[0]}", why, refusal(BrowserLink.WEB_PREFIX + u.substring(BrowserLink.PREFIX.length), num(row[2])))
        }
    }

    @Test @Suppress("UNCHECKED_CAST") fun refusesEveryBadQr() {
        val bad = V["qr_refused"] as List<List<Any?>>
        assertTrue(bad.size >= 5)
        for (row in bad) assertNotNull("refused: ${row[0]}", refusal(row[1] as String, num(row[2])))
        val by = bad.associate { (it[0] as String) to refusal(it[1] as String, num(it[2])) }
        assertEquals("expired", by["expired"]); assertEquals("bad signature", by["changed site"]); assertEquals("bad signature", by["changed op"])
        assertEquals("field twice", by["field twice"]); assertEquals("unknown field", by["unknown field"])
    }

    @Test fun refusesWhatTheFormsForbid() {
        fun swap(a: String, b: String) = uri.replace(a, b).also { assertTrue(it != uri) }
        assertNotNull(refusal("https://example.com/?v=1", now))
        assertNotNull(refusal(swap("v=1&", "v=2&"), now))
        assertNotNull(refusal(swap("&o=1", "&o=4"), now))
        assertNotNull(refusal(swap("&t=1798000000", "&t=179800000"), now))
        assertNotNull(refusal(swap("&r=nos.lol,relay.damus.io", "&r=wss://nos.lol"), now))
        assertNotNull(refusal(swap("&r=nos.lol,relay.damus.io", "&r=NOS.lol"), now))
        assertNotNull(refusal(swap("&r=nos.lol,relay.damus.io", "&r=a,b,c,d,e"), now))
        assertNotNull(refusal(swap("&s=eessplatform.eess.gov.au", "&s=%0Aevil"), now))
        assertNotNull(refusal(swap("&s=eessplatform.eess.gov.au", "&s=%zz"), now))
        assertNotNull(refusal(swap("&s=eessplatform.eess.gov.au", "&s=%20"), now))
        assertNotNull(refusal(swap("&s=eessplatform.eess.gov.au", ""), now))
        assertNotNull(refusal(swap("&b=eb5m", "&b=eb5n"), now))                  // another browser key: not its signature
        assertNotNull(refusal(uri.dropLast(1), now))                              // a cut signature
        assertNotNull(refusal(uri + "&", now))
        assertNotNull(refusal(uri + "x".repeat(1200), now))
        // no username is a QR too, but only with its own signature
        assertEquals("bad signature", refusal(swap("&u=accounts%40example.com", ""), now))
    }

    @Test fun reachesTheCode() {
        val f = BrowserLink.readQr(uri, now)
        assertEquals(V["code"], BrowserLink.code(f.b, f.e, keys()["phone_pk"]!!.unhex()))
        assertEquals(V["code"], BrowserLink.Session(f, phoneSk).code)
    }

    @Test fun makesTheHelloByteForByte() {
        val h = m("hello")
        val f = BrowserLink.readQr(uri, now)
        assertEquals(h["plaintext"], BrowserLink.helloBody("iPhone"))
        assertEquals(h["conversation_key"], Nip44.conversationKey(phoneSk, f.e)!!.hex())
        val ev = BrowserLink.Session(f, phoneSk).hello("iPhone", num(h["created_at"]), (h["nonce"] as String).unhex(), ByteArray(32))!!
        assertEquals(h["content"], ev.content)
        assertEquals(h["event_id"], ev.id)
        val want = event("hello")
        assertEquals(want.pubkey, ev.pubkey); assertEquals(want.kind, ev.kind); assertEquals(want.tags, ev.tags); assertEquals(want.createdAt, ev.createdAt)
        assertTrue(ev.signatureHolds)
    }

    @Test fun opensAllThreeEvents() {
        // the hello and the result are to the browser's session key; the done is to the phone
        for ((name, sk, from) in listOf(Triple("hello", sessionSk, "phone_pk"), Triple("result", sessionSk, "phone_pk"), Triple("done", phoneSk, "session_pk"))) {
            val ev = event(name)
            assertTrue("$name: id and signature", ev.signatureHolds)
            val o = BrowserLink.open(sk, ev)
            assertNotNull("$name opens", o)
            assertEquals(keys()[from], o!!.from)
            assertEquals(MiniJson.obj(m(name)["plaintext"] as String), o.body)
            // not for the other side's key, and not with a byte changed
            assertNull(BrowserLink.open(if (name == "done") sessionSk else phoneSk, ev))
            val d = LinkedHashMap(@Suppress("UNCHECKED_CAST") (m(name)["event"] as Map<String, Any?>))
            d["created_at"] = (d["created_at"] as Double) + 1
            assertNull("$name: a changed event is refused", BrowserLink.open(sk, LinkEvent.fromMap(d)!!))
        }
        assertEquals(m("result")["plaintext"], BrowserLink.resultBody("Corr3ct-Horse!battery"))
        assertEquals(m("done")["plaintext"], "{\"t\":\"done\",\"filled\":2}")
    }

    @Test fun bodies() {
        assertEquals("{\"t\":\"result\",\"ok\":true,\"p\":\"a\\\"b\\\\c\",\"u\":\"me\",\"c\":\"old\"}", BrowserLink.resultBody("a\"b\\c", "me", "old"))
        assertEquals("{\"t\":\"result\",\"ok\":true,\"p\":\"p\",\"c\":\"old\"}", BrowserLink.resultBody("p", null, "old"))
        assertNull(BrowserLink.resultBody("")); assertNull(BrowserLink.resultBody("x".repeat(201))); assertNull(BrowserLink.resultBody("p", "u".repeat(101)))
        assertNull(BrowserLink.resultBody("p", null, ""))
        assertEquals("{\"t\":\"result\",\"ok\":false,\"why\":\"no-login\"}", BrowserLink.failedBody("no-login"))
        assertEquals("{\"t\":\"result\",\"ok\":false,\"why\":\"error\"}", BrowserLink.failedBody("something else"))
        assertEquals("{\"t\":\"hello\",\"v\":1,\"n\":\"Pixel 9\"}", BrowserLink.helloBody("  Pixel\u00e9 9\n"))
        assertEquals(40, BrowserLink.phoneName("x".repeat(60)).length)
    }

    @Test fun aSessionAnswersOnceAndHearsOnlyItsBrowser() {
        val f = BrowserLink.readQr(uri, now)
        val s = BrowserLink.Session(f, phoneSk)
        val done = event("done")
        assertNull("no done before the result went out", s.done(done, now + 21))
        assertNotNull(s.result(BrowserLink.resultBody("pw")!!, now + 20))
        assertNull("one result a session", s.result(BrowserLink.resultBody("pw2")!!, now + 21))
        // a done from another key, to this phone, is not the browser's
        val stranger = BrowserLink.seal("0000000000000000000000000000000000000000000000000000000000000005".unhex(), s.pub, "{\"t\":\"done\",\"filled\":2}", now + 21)!!
        assertNull(s.done(stranger, now + 21))
        // the browser's hello-shaped message is not a done
        assertNull(s.done(BrowserLink.seal(sessionSk, s.pub, "{\"t\":\"hello\",\"v\":1}", now + 21)!!, now + 21))
        assertNull("too late", BrowserLink.Session(f, phoneSk).also { it.result(BrowserLink.resultBody("pw")!!, now + 20) }.done(done, now + 361))
        assertEquals(2, s.done(done, now + 21))
        assertNull("once", s.done(done, now + 22))
        assertEquals("{\"kinds\":[28333],\"#p\":[\"${keys()["phone_pk"]}\"],\"since\":${now - 60}}", s.filter())
        // a fresh session has its own key and so its own code
        val t = BrowserLink.Session(f)
        assertTrue(!t.pub.contentEquals(s.pub))
    }

    @Test fun pairedBrowsersAndTrust() {
        val f = BrowserLink.readQr(uri, now)
        val mine = BrowserLink.Browser(f.b.hex(), f.name, 1798000000)
        val other = BrowserLink.Browser("11".repeat(32), "Firefox on Linux", 1797000000)
        assertEquals(BrowserLink.Trust.FIRST, BrowserLink.trust(f, emptyList()))
        assertEquals(BrowserLink.Trust.KNOWN, BrowserLink.trust(f, listOf(other, mine)))
        assertEquals(BrowserLink.Trust.UNKNOWN, BrowserLink.trust(f, listOf(other)))
        // a saved password never goes to a browser that is not paired yet without the warning, even the first one
        val fill = BrowserLink.Fields(BrowserLink.OP_FILL, f.b, f.e, f.t, f.relays, f.name, f.site, f.user)
        assertEquals(BrowserLink.Trust.UNKNOWN, BrowserLink.trust(fill, emptyList()))
        assertEquals(BrowserLink.Trust.KNOWN, BrowserLink.trust(fill, listOf(mine)))
        val back = BrowserLink.browsers(BrowserLink.browsersText(listOf(mine, other)))
        assertEquals(2, back.size); assertEquals(mine.key, back[0].key); assertEquals("Firefox on Linux", back[1].name); assertEquals(1797000000L, back[1].pairedAt)
        assertEquals(0, BrowserLink.browsers("").size); assertEquals(0, BrowserLink.browsers("zz\t1\tx").size)
    }
}
