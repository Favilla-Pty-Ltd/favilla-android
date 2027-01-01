// A bunker:// link from the Autofill sheet (firmware issue #189). The same checks as the iPhone app's
// Tests/main.swift. Not run against a KEY.
package io.favillakey.protocol

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class BunkerLinkTest {
    private val key = "22".repeat(32)
    private val secret = "0123456789abcdef0123456789abcdef"
    private val allowed = byteArrayOf(1) + key.unhex() + secret.toByteArray()
    private fun ack(rsp: Int, body: ByteArray) = AppChannel.Answer(rsp, 1, body)

    @Test fun theNameTheKeyShows() {
        assertEquals("coracle.social", BunkerLink.label("https://www.Coracle.social/login?x=1"))
        assertEquals("New app", BunkerLink.label("  "))
        assertEquals("New app", BunkerLink.label(""))
        assertEquals("Amethyst", BunkerLink.label("Amethyst"))
        assertEquals("Nostr Vault", BunkerLink.label("  Nostr   Vault "))
        assertEquals("n", BunkerLink.label("ünï"))
        assertEquals("New app", BunkerLink.label("...."))
        assertEquals("a-very-long-subdomain.o", BunkerLink.label("a-very-long-subdomain.of.example.com"))
        assertEquals("0e636f7261636c652e736f6369616c", SignerMint.mintBody("coracle.social".toByteArray()).hex())
    }

    @Test fun theLink() {
        assertEquals("bunker://$key?relay=wss%3A%2F%2Frelay.favillakey.io&relay=wss%3A%2F%2Fnos.lol%2F&secret=$secret",
            BunkerLink.url(key, listOf("wss://relay.favillakey.io", "wss://nos.lol/"), secret))
        assertNull(BunkerLink.url(key, emptyList(), secret))
        assertNull(BunkerLink.url(key, listOf("ws://a.example"), secret))
        assertNull(BunkerLink.url("22", listOf("wss://a.example"), secret))
        assertNull(BunkerLink.url(key, listOf("wss://a.example"), "x&relay=wss://evil.example"))
        assertTrue(SignerMint.R_RESULT in AppChannel.encrypted)
    }

    @Test fun aBoxThatTakesABunkerLink() {
        assertTrue(BunkerLink.isBox("bunker://..."))
        assertTrue(BunkerLink.isBox("Paste your Bunker URL"))
        assertTrue(BunkerLink.isBox("name=bunker id=bunker-input"))
        assertFalse(BunkerLink.isBox("username"))
        assertFalse(BunkerLink.isBox("bunkering fuel order"))
        assertFalse(BunkerLink.isBox(""))
    }

    private class MintKey(val results: List<ByteArray>, val mint: Int = 0, val rsp: Int = 0xB1) {
        val asked = ArrayList<Int>(); val bodies = ArrayList<ByteArray>(); var polls = 0
        fun answer(cmd: Int, body: ByteArray): AppChannel.Answer {
            asked.add(cmd); bodies.add(body)
            return when (cmd) {
                0x3D -> { val host = "relay.favillakey.io".toByteArray(); AppChannel.Answer(0xBA, 1, "33".repeat(32).unhex() + byteArrayOf(1, host.size.toByte()) + host + byteArrayOf(0)) }
                0x5C -> AppChannel.Answer(rsp, 1, byteArrayOf(mint.toByte()))
                else -> AppChannel.Answer(0xC8, 1, results[minOf(polls++, results.size - 1)])
            }
        }
    }

    @Test fun infoFirstThenTheMintThenTheResult() = runBlocking {
        val good = MintKey(listOf(byteArrayOf(0, 0), byteArrayOf(0, 1), allowed))
        var menu = 0
        val g = BunkerLink.mint({ c, b -> good.answer(c, b) }, "coracle.social", seconds = 5, pollMs = 1) { shown -> if (!shown) menu++ }
        assertEquals(key, g.bunkerKey); assertEquals(secret, g.secret); assertEquals(1, menu); assertTrue(g.info.relays.isNotEmpty())
        assertEquals(listOf(0x3D, 0x5C, 0x5D, 0x5D, 0x5D), good.asked)
        assertArrayEquals(byteArrayOf(1), good.bodies[0])
        assertArrayEquals(SignerMint.mintBody("coracle.social".toByteArray()), good.bodies[1])
    }

    private fun why(k: MintKey, seconds: Int = 5): String = runBlocking {
        try { BunkerLink.mint({ c, b -> k.answer(c, b) }, "coracle.social", seconds = seconds, pollMs = 1); "" } catch (e: KeyFailure) { e.text }
    }

    @Test fun refusalsAreSaidPlainly() {
        assertEquals(BunkerLink.Words.DECLINED, why(MintKey(listOf(byteArrayOf(2)))))
        assertEquals(BunkerLink.Words.TIMED_OUT, why(MintKey(listOf(byteArrayOf(3)))))
        assertEquals(BunkerLink.Words.TIMED_OUT, why(MintKey(listOf(byteArrayOf(0, 1))), seconds = 0))
        val vault = MintKey(listOf(allowed), mint = 0x04, rsp = 0xBF)
        assertEquals(BunkerLink.Words.NOT_NOSTR, why(vault)); assertEquals(0, vault.polls)
        assertTrue(why(MintKey(listOf(allowed), mint = 0x07)).contains("too old"))
        assertTrue(why(MintKey(listOf(allowed), mint = 0x0C)).contains("16 apps"))
        assertEquals("Open Favilla, then press Continue", BunkerLink.Words.OPEN_FIRST)
        assertEquals("Sign-in link for a Nostr app", BunkerLink.Words.ROW)
    }

    @Test fun theBestThreeRelays() {
        val rs = listOf("wss://a.example", "wss://b.example", "wss://c.example", "wss://d.example", "wss://e.example")
        fun ck(ms: Int?, at: Long = 1000) = BunkerLink.RelayCheck(ms, at)
        assertEquals(listOf("wss://e.example", "wss://c.example", "wss://d.example"),
            BunkerLink.pick(rs, mapOf("wss://a.example" to ck(900), "wss://b.example" to ck(null), "wss://c.example" to ck(120), "wss://d.example" to ck(300), "wss://e.example" to ck(50)), now = 1000))
        assertEquals(listOf("wss://c.example", "wss://d.example", "wss://e.example"),
            BunkerLink.pick(rs, mapOf("wss://a.example" to ck(null), "wss://b.example" to ck(null), "wss://c.example" to ck(400)), now = 1000))
        assertEquals(listOf("wss://a.example", "wss://b.example"), BunkerLink.pick(rs.take(2), mapOf("wss://a.example" to ck(null), "wss://b.example" to ck(null)), now = 1000))
        assertEquals(rs.take(3), BunkerLink.pick(rs, emptyMap(), now = 1000))                       // never a link with none
        assertEquals(rs.take(3), BunkerLink.pick(rs, mapOf("wss://e.example" to ck(50, 1000)), now = 1000 + 7 * 3600))
        assertEquals("It will be able to ask your KEY to sign as you. It cannot read your messages unless you turn that on.", BunkerLink.Words.WHAT_IT_IS)
    }
}
