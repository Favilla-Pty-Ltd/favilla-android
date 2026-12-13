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
}
