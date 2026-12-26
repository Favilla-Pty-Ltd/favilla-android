package io.favillakey.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The KEY's menu names the app sends people to (firmware issue #164). The titles are the KEY's own
 *  rows in src/multisig_ui.inc: with #163 (branch bitcoin-menus, 741a5b39) and before it. The same
 *  checks as keyMenuChecks in the iPhone app's BitcoinCore tests. */
class KeyMenuTest {
    @Test fun withTheGuidedMenu() {
        assertEquals("Bitcoin > Wallets > Set up multisig > 1 Share this KEY", KeyMenu.path(true, KeyMenu.Row.Share))
        assertEquals("Bitcoin > Wallets > Set up multisig > 2 Add the wallet", KeyMenu.path(true, KeyMenu.Row.Add))
        assertEquals("Bitcoin > Wallets > Single-sig > Watch-only key", KeyMenu.path(true, KeyMenu.Row.Watch))
    }

    @Test fun beforeIt() {
        assertEquals("Bitcoin > Wallets > Join a multisig", KeyMenu.path(false, KeyMenu.Row.Share))
        assertEquals("Bitcoin > Wallets > Import multisig", KeyMenu.path(false, KeyMenu.Row.Add))
        assertEquals("Bitcoin > Wallets > Single-sig > Export watch-only", KeyMenu.path(false, KeyMenu.Row.Watch))
    }

    /** #164 section 4: the app's Address 6 is the KEY's Receive #5. The same checks as the iPhone app's. */
    @Test fun checkingAReceiveAddress() {
        val single = KeyMenu.receiveCheck(false, 5) ?: ""
        assertTrue(single.contains("Receive #5") && single.contains("Address 6") && !single.contains("Verify address"))
        assertTrue(single.contains("On the KEY: Bitcoin > Receive (then Single-sig, if it asks)"))
        assertTrue((KeyMenu.receiveCheck(false, 0) ?: "").contains("Address 1 here is Receive #0 there"))
        assertNotNull(KeyMenu.receiveCheck(false, 99)); assertNull(KeyMenu.receiveCheck(false, 100))
        val multi = KeyMenu.receiveCheck(true, 5) ?: ""
        assertTrue(multi.contains("On the KEY: Bitcoin > Receive > Verify address, then scan this code") && multi.contains("a tick and receive address #5 of this wallet") && !multi.contains("Yours:"))
        assertNotNull(KeyMenu.receiveCheck(true, 250))
    }

    @Test fun noRowIsCalledExportCosignerKey() {
        val all = listOf(KeyMenu.shareThisKey, KeyMenu.addTheWallet, KeyMenu.watchOnlyKey, KeyMenu.SEND_ADDRESSES)
        assertTrue(all.none { it.lowercase().contains("cosigner") })
        assertTrue(KeyMenu.GUIDED && KeyMenu.shareThisKey.endsWith("1 Share this KEY"))
    }
}
