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

    // The same vectors as the iPhone app's Tests/main.swift (firmware issue #143).
    @Test fun shortLinesAreTheFirstFiveBytesWithBit14() {
        val one = listOf("1E4C9B93F3F0682250B6CF8331B7EE68FD8")
        assertEquals("5baa6001401e4c9b93f3", AppChannel.healthBody("5BAA6", one, short = true)!!.hex())
        assertEquals("5baa6001c01e4c9b93f3", AppChannel.healthBody("5BAA6", one, more = true, short = true)!!.hex())
        assertEquals("5baa6001801e4c9b93f3f0682250b6cf8331b7ee68fd80", AppChannel.healthBody("5BAA6", one, more = true)!!.hex())
        val parts = AppChannel.healthParts("5BAA6", List(2100) { one[0] }, short = true)!!
        assertEquals(listOf(5 + 5000, 5 + 5000, 5 + 500), parts.map { it.size })
        assertNull(AppChannel.healthParts("5BAA6", List(99) { one[0] }, short = true))
        assertEquals(true, AppChannel.healthFallsBack(true, 0, true))
        assertEquals(false, AppChannel.healthFallsBack(true, 1, true))
        assertEquals(false, AppChannel.healthFallsBack(false, 0, true))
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
