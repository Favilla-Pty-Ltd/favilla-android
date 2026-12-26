package io.favillakey.protocol

import org.junit.Assert.assertEquals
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

    @Test fun noRowIsCalledExportCosignerKey() {
        val all = listOf(KeyMenu.shareThisKey, KeyMenu.addTheWallet, KeyMenu.watchOnlyKey, KeyMenu.SEND_ADDRESSES)
        assertTrue(all.none { it.lowercase().contains("cosigner") })
        assertTrue(KeyMenu.GUIDED && KeyMenu.shareThisKey.endsWith("1 Share this KEY"))
    }
}
