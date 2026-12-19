// The vault courier's pure byte and frame helpers, matching the iPhone app.
package io.favillakey.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VaultCourierTest {
    @Test fun relayUrlGuardsHost() {
        assertEquals("wss://vault.favillakey.io", VaultCourier.relayUrl("vault.favillakey.io"))
        assertEquals("wss://relay.example.com:7777", VaultCourier.relayUrl("relay.example.com:7777"))
        assertNull(VaultCourier.relayUrl(""))
        assertNull(VaultCourier.relayUrl("bad host/path"))
    }

    @Test fun objectTextIsVerbatim() {
        val frame = """["EVENT","v",{"id":"ab","kind":30078,"content":"x}y"}]"""
        assertEquals("""{"id":"ab","kind":30078,"content":"x}y"}""", VaultCourier.objectText(frame))
    }

    @Test fun putBodyLayout() {
        val b = VaultCourier.putBody(0x01020304, 0x05, byteArrayOf(9, 9))
        // total LE, offset LE, then the chunk
        assertArrayEquals(byteArrayOf(0x04, 0x03, 0x02, 0x01, 0x05, 0, 0, 0, 9, 9), b)
    }

    @Test fun parseGetChunk() {
        val body = byteArrayOf(0, /*total*/0x10, 0, 0, 0, /*offset*/0x00, 0, 0, 0, /*data*/7, 8, 9)
        val g = VaultCourier.parseGet(body)!!
        assertEquals(0, g.status); assertEquals(16, g.total); assertEquals(0, g.offset)
        assertArrayEquals(byteArrayOf(7, 8, 9), g.data)
        assertNull(VaultCourier.parseGet(byteArrayOf(0, 1, 2)))  // too short
    }

    @Test fun parsePutState() {
        val p = VaultCourier.parsePut(byteArrayOf(1, 19, 0x02, 0, 0x01, 0))!!
        assertEquals(1, p.state); assertEquals(19, p.result); assertEquals(2, p.added); assertEquals(1, p.removed)
    }

    @Test fun doneBodyTrims() {
        val b = VaultCourier.doneBody(2, "x".repeat(300))
        assertEquals(1 + 200, b.size)
        assertEquals(2, b.u8(0))
    }

    @Test fun wordsCoverKnownCodes() {
        assertEquals("Done.", VaultCourier.words(0))
        assertEquals("No backup found on the relay.", VaultCourier.words(11))
        assertEquals("The KEY answered code 99.", VaultCourier.words(99))
    }

    // Firmware issue #131: backup and restore are in VAULT mode only.
    @Test fun issue131Words() {
        assertEquals("Backup is in VAULT mode. Restart the KEY and choose VAULT.", VaultCourier.words(2))
        assertEquals("The KEY's signer chip needs its v31 firmware.", VaultCourier.words(3))
        assertEquals("The KEY is locked. Enter the VAULT PIN on the KEY.", VaultCourier.words(4))
        assertEquals("Backup is in VAULT mode. Restart the KEY and choose VAULT.", VaultCourier.refusal(0x04))
        assertEquals("Enter the VAULT PIN on the KEY.", VaultCourier.refusal(0x05))
        assertEquals("busy", VaultCourier.refusal(0x06))
    }

    @Test fun onlyAVaultSessionWithThePinInRuns() {
        assertEquals(VaultCourier.PIN_LINE, VaultCourier.gate(1))
        assertNull(VaultCourier.gate(2))
        assertEquals(VaultCourier.VAULT_MODE_LINE, VaultCourier.gate(3))
        assertEquals(VaultCourier.VAULT_MODE_LINE, VaultCourier.gate(4))
        // 0xBF 0x04 in VAULT mode is older firmware, not the wrong mode.
        assertEquals("This needs newer KEY firmware.", VaultCourier.said(VaultCourier.VAULT_MODE_LINE, 2))
        assertEquals(VaultCourier.VAULT_MODE_LINE, VaultCourier.said(VaultCourier.VAULT_MODE_LINE, 3))
        assertEquals("x", VaultCourier.said("x", 2))
    }

    @Test fun nudgeAsks() {
        assertEquals(1, VaultCourier.nudgeAsk(byteArrayOf(1, 0, 0, 0, 0, 1)))
        assertEquals(2, VaultCourier.nudgeAsk(byteArrayOf(1, 0, 0, 0, 0, 2, 1)))
        assertEquals(0, VaultCourier.nudgeAsk(byteArrayOf(1, 0, 0, 0, 0, 4)))      // bit2 is CIPHER's, not the vault's
        assertEquals(0, VaultCourier.nudgeAsk(byteArrayOf(1, 0, 0, 0, 0)))         // an older KEY's 5-byte nudge
    }

    // The KEY reads the event with a strict scanner: it must arrive byte for byte.
    @Test fun objectTextKeepsSpacesAndOrder() {
        val frame = "[\"EVENT\",\"v\", { \"sig\" : \"ab\",\"content\":\"\u00e9\" ,\"kind\":30078 } ]"
        assertEquals("{ \"sig\" : \"ab\",\"content\":\"\u00e9\" ,\"kind\":30078 }", VaultCourier.objectText(frame))
    }
}
