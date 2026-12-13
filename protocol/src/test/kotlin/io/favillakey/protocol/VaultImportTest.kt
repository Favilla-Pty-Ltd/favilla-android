// Import planning and parsing, matching the iPhone app's VaultImport.
package io.favillakey.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VaultImportTest {
    @Test fun csvHandlesQuotesAndNewlines() {
        val rows = VaultImport.csv("a,b,c\r\n\"x,y\",\"he said \"\"hi\"\"\",z\n")
        assertEquals(2, rows.size)
        assertEquals(listOf("a", "b", "c"), rows[0])
        assertEquals(listOf("x,y", "he said \"hi\"", "z"), rows[1])
    }

    @Test fun base32Decodes() {
        // "JBSWY3DPEHPK3PXP" is the RFC test vector for "Hello!Þ­¾ï"
        assertEquals("48656c6c6f21deadbeef", VaultImport.base32("JBSWY3DPEHPK3PXP")!!.hex())
        assertNull(VaultImport.base32("1"))   // 1 and 0 are not base32
    }

    @Test fun parsesOtpauthAndBareSecret() {
        val o = VaultImport.parseOtp("otpauth://totp/GitHub:me?secret=JBSWY3DPEHPK3PXP&digits=6&period=30") as VaultImport.Otp.Success
        assertEquals(6, o.totp.digits); assertEquals(30, o.totp.period); assertEquals("me", o.totp.account)
        val bare = VaultImport.parseOtp("JBSWY3DPEHPK3PXP") as VaultImport.Otp.Success
        assertEquals("", bare.totp.account)
        assertTrue(VaultImport.parseOtp("otpauth://hotp/x?secret=JBSWY3DPEHPK3PXP&counter=1") is VaultImport.Otp.Failure)
        assertTrue(VaultImport.parseOtp("otpauth://totp/x?secret=JBSWY3DPEHPK3PXP&digits=10") is VaultImport.Otp.Failure)
    }

    @Test fun normSiteTakesHost() {
        assertEquals("example.com", VaultImport.normSite("https://www.example.com/login", ""))
        assertEquals("github.com", VaultImport.normSite("github.com", ""))
        assertEquals("My Bank", VaultImport.normSite("", "My Bank"))
    }

    @Test fun planSkipsDuplicatesAndAlreadyOnKey() {
        val onKey = VaultImport.OnKey()
        onKey.pairs.add(VaultImport.key("existing.com", "me"))
        val rows = listOf(
            VaultImport.Row(url = "https://existing.com", user = "me", pass = "x"),    // already on the KEY
            VaultImport.Row(url = "https://new.com", user = "me", pass = "secret"),     // kept
            VaultImport.Row(url = "https://new.com", user = "me", pass = "secret"),     // same login, skipped
            VaultImport.Row(url = "", user = "", pass = ""),                             // no password, skipped
        )
        val p = VaultImport.plan(rows, "test", onKey)
        assertEquals(1, p.passwords)
        assertEquals("new.com", p.items[0].realSite)
        assertTrue(p.skipped.any { it.why == "already on the KEY" })
        assertTrue(p.skipped.any { it.why.startsWith("same login") })
        assertTrue(p.skipped.any { it.why == "no password" })
    }

    @Test fun codeLinksToSite() {
        val rows = listOf(VaultImport.Row(url = "https://site.com", user = "me", pass = "p", otp = "JBSWY3DPEHPK3PXP"))
        val p = VaultImport.plan(rows, "test", VaultImport.OnKey())
        assertEquals(1, p.passwords); assertEquals(1, p.codes)
        assertEquals("site.com", p.items.first { it.kind == VaultImport.Kind.CODE }.realSite)
    }

    @Test fun parseStatusExtended() {
        // state 1, reason 0, saved 2, failed 0, last 0x00, queued 0, kept 1, done 2, n=2 results [0x00,0x17]
        val b = byteArrayOf(1, 0, 2, 0, 0, 0, 0x00, 0, 1, 0, 2, 0, 2, 0x00, 0x17)
        val s = VaultImport.parseStatus(b)!!
        assertTrue(s.ext); assertEquals(2, s.saved); assertEquals(1, s.kept); assertEquals(2, s.done)
        assertEquals(listOf(0x00, 0x17), s.results)
    }
}
