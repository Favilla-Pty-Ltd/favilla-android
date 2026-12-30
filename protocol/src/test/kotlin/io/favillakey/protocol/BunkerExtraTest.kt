package io.favillakey.protocol
import org.junit.Assert.*
import org.junit.Test
class BunkerExtraTest {
    @Test fun decodeNudge() {
        val n = Bunker.decodeNudge(byteArrayOf(0x01,0,0,0, 3, 0x02, 0x03))!!
        assertEquals(1L, n.seq); assertEquals(3, n.waiting); assertEquals(2, n.vault); assertEquals(3, n.lock)
        assertNull(Bunker.decodeNudge(byteArrayOf(1,2)))
        assertEquals(null, Bunker.decodeNudge(byteArrayOf(1,0,0,0,5))!!.lock)  // older KEY, 5 bytes
    }
    @Test fun decodeInfo() {
        // pubkey 32 bytes of 0xAB, 1 relay "nos.lol"
        val host = "nos.lol".toByteArray()
        val b = ByteArray(32){0xAB.toByte()} + byteArrayOf(1, host.size.toByte()) + host
        val i = Bunker.decodeInfo(b)!!
        assertEquals("ab".repeat(32), i.pubkey)
        assertEquals(listOf("wss://nos.lol"), i.relays)
        assertNull(i.keys)
        assertEquals(listOf("ab".repeat(32)), i.all)
    }
    @Test fun decodeInfoWithKeys() {
        val host = "relay.damus.io".toByteArray()
        val b = ByteArray(32){0x11} + byteArrayOf(1, host.size.toByte()) + host + byteArrayOf(1) + ByteArray(32){0x22}
        val i = Bunker.decodeInfo(b)!!
        assertEquals(listOf("22".repeat(32)), i.keys)
        assertEquals(listOf("11".repeat(32), "22".repeat(32)), i.all)
    }
    @Test fun kindOf() {
        assertEquals(24133, Bunker.kindOf("""["EVENT","s",{"kind":24133,"id":"x"}]"""))
        assertEquals(1888, Bunker.kindOf("""["EVENT",{"kind": 1888}]"""))
        assertNull(Bunker.kindOf("""["OK","id",true]"""))
    }
}

class BunkerServeTest {
    private fun ack(rsp: Int, body: ByteArray) = AppChannel.Answer(rsp, 0L, body)
    // reply answer: flags, count, then [len u16][msg]
    private fun reply(more: Boolean, msgs: List<String>): ByteArray {
        var b = byteArrayOf((if (more) 1 else 0).toByte(), msgs.size.toByte())
        for (m in msgs) { val x = m.toByteArray(); b += byteArrayOf((x.size and 0xFF).toByte(), (x.size shr 8).toByte()) + x }
        return b
    }
    @Test fun servesOneRequest() = kotlinx.coroutines.runBlocking {
        val published = ArrayList<String>()
        val o = Bunker.serve(
            listOf("id1" to byteArrayOf(1,2,3)),
            caller = { _, _ -> ack(0xB9, reply(false, listOf("""["EVENT",{"kind":24133}]"""))) },
            publish = { msgs -> published.addAll(msgs); msgs.size },
            deadlineMs = System.currentTimeMillis() + 5000,
        )
        org.junit.Assert.assertEquals(1, o.taken)
        org.junit.Assert.assertEquals(1, o.replies)
        org.junit.Assert.assertEquals(1, o.sent)
        org.junit.Assert.assertFalse(o.waiting)
        org.junit.Assert.assertEquals(1, published.size)
    }
    @Test fun busyRequestWaits() = kotlinx.coroutines.runBlocking {
        var calls = 0
        val o = Bunker.serve(
            listOf("id1" to byteArrayOf(9)),
            caller = { cmd, _ -> calls++; if (calls == 1) ack(0xBF, byteArrayOf(0x06)) else ack(0xB9, reply(false, emptyList())) },
            publish = { it.size },
            deadlineMs = System.currentTimeMillis() + 5000,
        )
        // First call S_BUSY -> held in later; once the KEY is free it is retried and taken.
        org.junit.Assert.assertEquals(1, o.taken)
    }

    // ---- 30 Dec 2026 (firmware issue #181): the serve loop NIP-55 will also stand on, case by case.

    private fun drops(more: Boolean, ids: List<Pair<ByteArray, Int>>): ByteArray {
        var b = byteArrayOf(((if (more) 1 else 0) or 2).toByte(), 0, ids.size.toByte())
        for ((id, why) in ids) b += id + byteArrayOf(why.toByte())
        return b
    }

    @Test fun pollsWhileTheKeySaysMore() = kotlinx.coroutines.runBlocking {
        // The KEY's own shape since 11m: the request is taken with "more", the reply comes on a later poll.
        val cmds = ArrayList<Int>()
        val published = ArrayList<String>()
        var polls = 0
        val o = Bunker.serve(
            listOf("id1" to "{}".toByteArray()),
            caller = { cmd, _ ->
                cmds.add(cmd)
                if (cmd == AppChannel.C_NIP46) ack(0xB9, reply(true, emptyList()))
                else { polls++; if (polls < 3) ack(0xB9, reply(true, emptyList())) else ack(0xB9, reply(false, listOf("""["EVENT",{"kind":24133,"id":"r"}]"""))) }
            },
            publish = { msgs -> published.addAll(msgs); msgs.size },
            deadlineMs = System.currentTimeMillis() + 8000,
        )
        assertEquals(listOf(AppChannel.C_NIP46, AppChannel.C_NIP46_POLL, AppChannel.C_NIP46_POLL, AppChannel.C_NIP46_POLL), cmds)
        assertEquals(1, o.taken); assertEquals(1, o.replies); assertEquals(1, published.size); assertFalse(o.waiting); assertNull(o.error)
    }

    @Test fun aLockedKeyStopsAndTakesNothing() = kotlinx.coroutines.runBlocking {
        val seen = ArrayList<String>()
        val o = Bunker.serve(
            listOf("id1" to "{}".toByteArray(), "id2" to "{}".toByteArray()),
            caller = { _, _ -> ack(0xBF, byteArrayOf(0x05)) },
            publish = { it.size },
            deadlineMs = System.currentTimeMillis() + 3000,
            seen = { seen.addAll(it) },
        )
        assertEquals(0, o.taken); assertTrue(seen.isEmpty())
        assertEquals("Your KEY is locked. Enter the NOSTR PIN on the KEY.", o.error)
    }

    @Test fun aKeyInAnotherModeSaysSo() = kotlinx.coroutines.runBlocking {
        val o = Bunker.serve(listOf("id1" to "{}".toByteArray()), caller = { _, _ -> ack(0xBF, byteArrayOf(0x04)) }, publish = { it.size }, deadlineMs = System.currentTimeMillis() + 3000)
        assertEquals(0, o.taken)
        assertEquals("Your KEY isn't in Bluetooth mode. On the KEY: Settings > Network > Change mode > Bluetooth.", o.error)
    }

    @Test fun anUnreadableOrOversizeRequestIsSkippedNotRetried() = kotlinx.coroutines.runBlocking {
        val seen = ArrayList<String>(); val sent = ArrayList<Int>()
        val o = Bunker.serve(
            listOf("big" to ByteArray(32_769), "bad" to "x".toByteArray(), "ok" to "{}".toByteArray()),
            caller = { _, body -> sent.add(body.size); if (body.size == 1) ack(0xBF, byteArrayOf(0x07)) else ack(0xB9, reply(false, emptyList())) },
            publish = { it.size },
            deadlineMs = System.currentTimeMillis() + 3000,
            seen = { seen.addAll(it) },
        )
        assertEquals(listOf(1, 2), sent)                    // the oversize one never reached the KEY
        assertEquals(listOf("big", "bad", "ok"), seen)      // none of them is tried again
        assertEquals(1, o.taken); assertNull(o.error)
    }

    @Test fun dropsAreLoggedAndNothingIsPublishedForThem() = kotlinx.coroutines.runBlocking {
        val log = ArrayList<String>(); var published = 0
        val o = Bunker.serve(
            listOf("id1" to "{}".toByteArray()),
            caller = { _, _ -> ack(0xB9, drops(false, listOf(ByteArray(8) { 0x11 } to 1, ByteArray(8) { 0x22 } to 5))) },
            publish = { published += it.size; it.size },
            deadlineMs = System.currentTimeMillis() + 3000,
            log = { log.add(it) },
        )
        assertEquals(0, published); assertEquals(0, o.replies); assertEquals(1, o.taken)
        assertTrue(log.any { it.contains("1111111111111111") && it.contains("unpaired") })
        assertTrue(log.any { it.contains("2222222222222222") && it.contains("throttled") })
    }

    @Test fun anAnswerThatCannotBeReadPublishesNothing() = kotlinx.coroutines.runBlocking {
        var published = 0
        // count says one reply, but the bytes stop short
        val o = Bunker.serve(listOf("id1" to "{}".toByteArray()), caller = { _, _ -> ack(0xB9, byteArrayOf(0, 1, 5, 0, 0x5B)) }, publish = { published += it.size; it.size }, deadlineMs = System.currentTimeMillis() + 3000)
        assertEquals(0, published); assertEquals(0, o.taken); assertNotNull(o.error)
    }

    @Test fun aKeyThatNeverFinishesEndsAtTheTimeLimitStillWaiting() = kotlinx.coroutines.runBlocking {
        val began = System.currentTimeMillis()
        val o = Bunker.serve(listOf("id1" to "{}".toByteArray()), caller = { _, _ -> ack(0xB9, reply(true, emptyList())) }, publish = { it.size }, deadlineMs = began + 1500)
        assertTrue(o.waiting); assertNull(o.error); assertEquals(1, o.taken)
        assertTrue(System.currentTimeMillis() - began < 2500)
    }

    @Test fun aBusyKeyKeepsTheRestInOrder() = kotlinx.coroutines.runBlocking {
        // The KEY holds 8: the ninth is refused busy and must come back, with those behind it, in order.
        val o = Bunker.serve(
            listOf("a" to "{}".toByteArray(), "b" to "{}".toByteArray(), "c" to "{}".toByteArray()),
            caller = { cmd, _ -> if (cmd == AppChannel.C_NIP46_POLL) ack(0xB9, reply(true, emptyList())) else ack(0xBF, byteArrayOf(0x06)) },
            publish = { it.size },
            deadlineMs = System.currentTimeMillis() + 1500,
        )
        assertEquals(0, o.taken); assertEquals(listOf("a", "b", "c"), o.later.map { it.first })
    }

    @Test fun aLinkThatDropsIsAnErrorNotACrash() = kotlinx.coroutines.runBlocking {
        val o = Bunker.serve(listOf("id1" to "{}".toByteArray()), caller = { _, _ -> throw KeyFailure("The KEY dropped the link.") }, publish = { it.size }, deadlineMs = System.currentTimeMillis() + 3000)
        assertEquals(0, o.taken); assertEquals("The KEY dropped the link.", o.error)
    }

    @Test fun infoRefusesWhatIsNotAWholeAnswer() {
        val host = "nos.lol".toByteArray()
        val good = ByteArray(32) { 0x33 } + byteArrayOf(1, host.size.toByte()) + host
        assertNotNull(Bunker.decodeInfo(good))
        assertNull(Bunker.decodeInfo(good.copyOfRange(0, good.size - 1)))                                   // a relay cut short
        assertNull(Bunker.decodeInfo(ByteArray(32) { 0x33 } + byteArrayOf(0)))                               // no relay at all
        assertNull(Bunker.decodeInfo(ByteArray(32) { 0x33 } + byteArrayOf(1, 9) + "bad host!".toByteArray())) // not a host name
        assertNull(Bunker.decodeInfo(good + byteArrayOf(2) + ByteArray(32)))                                 // says two keys, holds one
    }
}
