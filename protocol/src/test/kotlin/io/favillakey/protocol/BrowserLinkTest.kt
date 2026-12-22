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
        assertEquals("bad field", refusal(swap("&o=1", "&o=5"), now))             // op 4 is page by page since issue #145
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

    // ---- Page by page (op 4, firmware issue #145): browser_link_pages_vectors.json is the firmware's
    // extension/link_pages_vectors.json, ten steps in order. Never change it to fit the code.

    private val P: Map<String, Any?> by lazy { MiniJson.obj(javaClass.getResource("/browser_link_pages_vectors.json")!!.readText())!! }
    @Suppress("UNCHECKED_CAST") private fun steps() = P["steps"] as List<Map<String, Any?>>
    @Suppress("UNCHECKED_CAST") private fun pk(who: String) = ((P["keys"] as Map<String, String>)[who]!!).unhex()
    @Suppress("UNCHECKED_CAST") private fun pagesQr(): BrowserLink.Fields { val q = P["qr"] as Map<String, Any?>; return BrowserLink.readQr(q["uri"] as String, num(q["now"])) }
    private fun stepEvent(s: Map<String, Any?>): LinkEvent = LinkEvent.fromMap(@Suppress("UNCHECKED_CAST") (s["event"] as Map<String, Any?>))!!
    private fun nonce(s: Map<String, Any?>) = (s["nonce"] as String).unhex()
    private fun at(s: Map<String, Any?>) = num(s["created_at"])
    /** A message from the browser's session key to the phone, for the rules the kept steps do not reach. */
    private fun fromBrowser(body: String, t: Long, secret: ByteArray = pk("session")): LinkEvent = BrowserLink.seal(secret, SchnorrEC.xonly(pk("phone"))!!, body, t)!!

    @Test fun pagesTheKeptStepsInOrder() {
        val f = pagesQr()
        assertEquals(BrowserLink.OP_PAGES, f.op); assertEquals("shop.example", f.site); assertEquals("", f.user)
        val s = BrowserLink.Pages(f, pk("phone"))
        assertEquals(P["code"], s.code)
        val st = steps()
        assertEquals(10, st.size)
        // every kept step opens to its plaintext with the key it is for
        for (x in st) assertEquals(MiniJson.obj(x["plaintext"] as String), BrowserLink.open(if (x["from"] == "phone") pk("session") else pk("phone"), stepEvent(x))!!.body)
        fun same(ev: LinkEvent?, x: Map<String, Any?>) { assertNotNull(ev); assertEquals(x["content"], ev!!.content); assertEquals(x["event_id"], ev.id) }
        same(s.hello("iPhone", at(st[0]), nonce(st[0])), st[0])
        // page one: the username, and only the username
        val a1 = (s.feed(stepEvent(st[1]), at(st[1])) as BrowserLink.Pages.Step.Asked).ask
        assertEquals(1, a1.i); assertEquals("user", a1.what); assertNull(a1.user)
        assertNull(s.feed(stepEvent(st[1]), at(st[1])))                                   // the same ask again is not taken
        same(s.got(1, BrowserLink.gotBody(1, "user", user = "me@example.com")!!, at(st[2]), nonce(st[2])), st[2])
        assertNull(s.got(1, BrowserLink.gotBody(1, "user", user = "me@example.com")!!, at(st[2])))   // an ask is answered once
        val d1 = s.feed(stepEvent(st[3]), at(st[3])) as BrowserLink.Pages.Step.Done
        assertEquals(1, d1.i); assertEquals(1, d1.filled)
        assertNull(s.feed(stepEvent(st[3]), at(st[3])))
        // page two: the password, for the username the page shows
        val a2 = (s.feed(stepEvent(st[4]), at(st[4])) as BrowserLink.Pages.Step.Asked).ask
        assertEquals(2, a2.i); assertEquals("login", a2.what); assertEquals("me@example.com", a2.user)
        same(s.got(2, BrowserLink.gotBody(2, "login", password = "Corr3ct-Horse!battery")!!, at(st[5]), nonce(st[5])), st[5])
        assertEquals(2, (s.feed(stepEvent(st[6]), at(st[6])) as BrowserLink.Pages.Step.Done).i)
        // page three: a code the KEY does not have; the session stays open
        val a3 = (s.feed(stepEvent(st[7]), at(st[7])) as BrowserLink.Pages.Step.Asked).ask
        assertEquals("code", a3.what)
        same(s.got(3, BrowserLink.gotFailed(3, "no-login"), at(st[8]), nonce(st[8])), st[8])
        assertTrue(!s.over)
        assertTrue(s.feed(stepEvent(st[9]), at(st[9])) is BrowserLink.Pages.Step.End)
        assertTrue(s.over)
        assertNull(s.feed(fromBrowser("{\"t\":\"ask\",\"i\":4,\"w\":\"user\"}", f.t + 50), f.t + 50))   // nothing after end
        assertNull(s.end(f.t + 51))
    }

    @Test fun pagesTakesEachAskOnceInOrderOneAtATime() {
        val f = pagesQr(); val t = f.t
        fun ask(i: Int, w: String = "user", extra: String = "") = fromBrowser("{\"t\":\"ask\",\"i\":$i,\"w\":\"$w\"$extra}", t + 10)
        var s = BrowserLink.Pages(f, pk("phone"))
        assertNull(s.feed(ask(2), t + 10))                                               // out of order
        assertNull(s.feed(ask(0), t + 10))
        assertNull(s.feed(ask(1, "other"), t + 10))                                      // not a thing a page asks
        assertNull(s.feed(ask(1, "new"), t + 10))                                        // a new login needs a username
        assertNull(s.feed(ask(1, "login", ",\"u\":\"" + "x".repeat(101) + "\""), t + 10))
        assertNull(s.feed(fromBrowser("{\"t\":\"ask\",\"i\":1,\"w\":\"user\"}", t + 10, secret = "08".padStart(64, '0').unhex()), t + 10))   // another key
        assertNotNull(s.feed(ask(1, "new", ",\"u\":\"me@example.com\""), t + 10))
        assertNull(s.feed(ask(2), t + 11))                                               // one at a time: ask 1 is still open
        assertNull(s.got(2, BrowserLink.gotFailed(2, "timeout"), t + 12))                // only the open ask is answered
        assertNotNull(s.got(1, BrowserLink.gotFailed(1, "timeout"), t + 12))
        assertNull(s.feed(fromBrowser("{\"t\":\"done\",\"i\":2,\"filled\":1}", t + 13), t + 13))   // a done for an ask not answered
        assertNotNull(s.feed(ask(2), t + 14))                                            // a refusal leaves the session open
        // eight at most
        s = BrowserLink.Pages(f, pk("phone"))
        var n = 0
        for (i in 1..12) if (s.feed(ask(i), t + 10) != null) { n++; assertNotNull(s.got(i, BrowserLink.gotFailed(i, "timeout"), t + 11)) }
        assertEquals(BrowserLink.MAX_ASKS, n)
        // nothing after five minutes; the phone's own end is said once
        s = BrowserLink.Pages(f, pk("phone"))
        assertNull(s.feed(ask(1), t + 301)); assertTrue(s.late(t + 301)); assertTrue(!s.late(t + 300))
        val end = s.end(t + 20)!!
        assertEquals("end", BrowserLink.open(pk("session"), end)!!.body["t"])
        assertTrue(s.over); assertNull(s.feed(ask(1), t + 21)); assertNull(s.end(t + 22))
    }

    @Test fun aPageAnswerCarriesWhatItsPageAskedForAndNothingMore() {
        assertEquals("{\"t\":\"got\",\"i\":1,\"ok\":true,\"u\":\"me@example.com\"}", BrowserLink.gotBody(1, "user", user = "me@example.com"))
        assertNull(BrowserLink.gotBody(1, "user", user = "me@example.com", password = "secret"))      // never a password on a username page
        assertNull(BrowserLink.gotBody(1, "user"))
        assertEquals("{\"t\":\"got\",\"i\":2,\"ok\":true,\"p\":\"pw\",\"u\":\"me\"}", BrowserLink.gotBody(2, "login", user = "me", password = "pw"))
        assertNull(BrowserLink.gotBody(2, "login", password = "x".repeat(201)))
        assertNull(BrowserLink.gotBody(2, "login", password = "pw", current = "old"))
        assertEquals("{\"t\":\"got\",\"i\":3,\"ok\":true,\"o\":\"492039\"}", BrowserLink.gotBody(3, "code", code = "492039"))
        assertNull(BrowserLink.gotBody(3, "code", code = "12a456")); assertNull(BrowserLink.gotBody(3, "code", code = "12345")); assertNull(BrowserLink.gotBody(3, "code", code = "492039", password = "pw"))
        assertEquals("{\"t\":\"got\",\"i\":4,\"ok\":true,\"p\":\"pw\"}", BrowserLink.gotBody(4, "new", password = "pw"))
        assertNull(BrowserLink.gotBody(4, "new", password = "pw", user = "me"))
        assertEquals("{\"t\":\"got\",\"i\":5,\"ok\":true,\"p\":\"new\",\"c\":\"old\",\"u\":\"me\"}", BrowserLink.gotBody(5, "change", user = "me", password = "new", current = "old"))
        assertNull(BrowserLink.gotBody(5, "change", password = "new"))
        assertEquals("{\"t\":\"got\",\"i\":6,\"ok\":false,\"why\":\"error\"}", BrowserLink.gotFailed(6, "something else"))
        // op 4 can ask for a saved login, so its trust is op 3's: never the easy pairing page
        assertEquals(BrowserLink.Trust.UNKNOWN, BrowserLink.trust(pagesQr(), emptyList()))
        assertEquals(BrowserLink.Trust.KNOWN, BrowserLink.trust(pagesQr(), listOf(BrowserLink.Browser(pagesQr().b.hex(), "Chrome", 1))))
    }
}
