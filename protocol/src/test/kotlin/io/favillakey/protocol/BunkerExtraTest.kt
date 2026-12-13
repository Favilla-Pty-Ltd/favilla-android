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
