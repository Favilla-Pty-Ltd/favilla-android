// Breach-check packing (HEALTH), the same bytes as the iPhone app's AppChannel.
package io.favillakey.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HealthTest {
    @Test fun packsHex() {
        assertArrayEquals(byteArrayOf(0xAB.toByte(), 0xCD.toByte(), 0xE0.toByte()), AppChannel.packHex("ABCDE0"))
        assertArrayEquals(byteArrayOf(0x01, 0x23), AppChannel.packHex("0123"))
        assertNull(AppChannel.packHex("ABC"))   // odd length
        assertNull(AppChannel.packHex("ABXG"))  // bad digit
    }

    @Test fun parsesHibpKeepingSeenOnly() {
        // One real line (count 3), one padding line (count 0), one too-short.
        val sfx = "0".repeat(35)
        val text = "$sfx:3\r\n" + "1".repeat(35) + ":0\r\n" + "2".repeat(34) + ":5\r\n"
        val (kept, lines) = AppChannel.parseHibp(text)
        assertEquals(3, lines)
        assertEquals(listOf(sfx), kept)
    }

    @Test fun healthBodyShape() {
        val prefix = "ABCDE"
        val suffixes = (0 until 100).map { "%035X".format(it) }  // 100 >= HEALTH_MIN
        val parts = AppChannel.healthParts(prefix, suffixes)!!
        assertEquals(1, parts.size)
        val b = parts[0]
        // 3 bytes prefix + 2 bytes count + 100 * 18 bytes suffix
        assertEquals(3 + 2 + 100 * 18, b.size)
        assertArrayEquals(AppChannel.packHex(prefix + "0"), b.copyOfRange(0, 3))
        assertEquals(100, (b[3].toInt() and 0xFF) or ((b[4].toInt() and 0xFF) shl 8))  // no 'more' bit
    }

    @Test fun healthPartsSplitsOverThousandWithMoreBit() {
        val prefix = "FFFFF"
        val suffixes = (0 until 1500).map { "%035X".format(it) }
        val parts = AppChannel.healthParts(prefix, suffixes)!!
        assertEquals(2, parts.size)
        // First part: 1000 with bit 15 set.
        val n0 = (parts[0][3].toInt() and 0xFF) or ((parts[0][4].toInt() and 0xFF) shl 8)
        assertEquals(1000 or 0x8000, n0)
        // Second part: 500, no more bit.
        val n1 = (parts[1][3].toInt() and 0xFF) or ((parts[1][4].toInt() and 0xFF) shl 8)
        assertEquals(500, n1)
    }

    @Test fun tooShortBucketIsNotSent() {
        val suffixes = (0 until 99).map { "%035X".format(it) }  // < HEALTH_MIN
        assertNull(AppChannel.healthParts("ABCDE", suffixes))
    }
}

class SpokenNameTest {
    @Test fun stripsLeadersAndSpokenLetters() {
        assertEquals("Forge PC", AppChannel.spokenName("log into Forge P.C."))
        assertEquals("Forge PC", AppChannel.spokenName("sign in to the Forge PC"))
        assertEquals("amazon.com", AppChannel.spokenName("open amazon.com"))
        assertEquals("GitHub", AppChannel.spokenName("my GitHub!"))
        org.junit.Assert.assertNull(AppChannel.spokenName("sign in to"))
    }
}
