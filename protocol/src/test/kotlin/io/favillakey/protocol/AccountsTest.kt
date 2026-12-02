package io.favillakey.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountsTest {
    private fun pw(n: Int, site: String, user: String, raw: Int, also: List<String>? = null) =
        AppChannel.ListEntry(false, site, user, health = AppChannel.Health(raw), id = ByteArray(8) { n.toByte() }, websites = also)
    private fun pk(site: String, user: String, cred: Int, handle: Int) =
        AppChannel.ListEntry(true, site, user, credentialId = ByteArray(34) { cred.toByte() }, userHandle = ByteArray(16) { handle.toByte() })

    // The iPhone app's sample data (Demo in Shared/KeyLink.swift).
    private val sample = listOf(
        pw(1, "example-bank.com", "you@example.com", 0x62), pw(2, "mail.example.com", "you@example.com", 0x52),
        pw(3, "shop.example.net", "you", 0x41), pw(4, "code.example.org", "you", 0xC7),
        pw(5, "news.example.com", "reader", 0x4F), pw(6, "cloud.example.io", "you@example.com", 0x47),
        pk("cloud.example.io", "you@example.com", 0xA1, 1), pk("cloud.example.io", "", 0xB2, 1), pk("forum.example.org", "you", 0xC3, 2),
    )

    @Test fun oneAccountOneRow() {
        val p = Accounts.page(sample)
        assertEquals(6, p.logins.size)
        assertEquals(2, p.logins.first { it.site == "cloud.example.io" }.passkeys.size)   // the nameless passkey shares the handle
        assertTrue(p.logins.filter { it.site != "cloud.example.io" }.all { it.passkeys.isEmpty() })
        assertEquals(listOf("forum.example.org"), p.passkeyOnly.map { it.site })
        assertEquals("you", p.passkeyOnly[0].user)
    }

    @Test fun differentHandlesStayApartAndWebsitesCount() {
        val all = listOf(
            pw(1, "google.com", "me@example.com", 0x47, also = listOf("accounts.google.com", "youtube.com")),
            pk("accounts.google.com", "me@example.com", 1, 1), pk("accounts.google.com", "other@example.com", 2, 2), pk("youtube.com", "ME@example.com", 3, 3),
            pw(2, "google.com (old)", "me@example.com", 0x41),
        )
        val p = Accounts.page(all)
        assertEquals(1, p.logins.size)                       // the old copy is not a row
        assertEquals(2, p.logins[0].passkeys.size)           // the google one and the youtube one, by the login's websites
        assertEquals(listOf("other@example.com"), p.passkeyOnly.map { it.user })
    }

    @Test fun health() {
        val v = Accounts.VaultHealth(sample.filter { !it.passkey })
        assertEquals(6, v.total); assertEquals(3, v.strong); assertEquals(3, v.attention)   // "3 of 6 strong", "3 need attention"
        assertEquals("Breached", Accounts.verdict(AppChannel.Health(0x62)))
        assertEquals("Reused", Accounts.verdict(AppChannel.Health(0x52)))
        assertEquals("Weak", Accounts.verdict(AppChannel.Health(0x41)))
        assertEquals("Not checked", Accounts.verdict(AppChannel.Health(0x03)))
        assertNull(Accounts.verdict(AppChannel.Health(0x47)))
    }
}
