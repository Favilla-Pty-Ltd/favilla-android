package io.favillakey.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertFalse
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
        // The words for a KEY before 11iu (iu11 = false); drop11iu holds the ones in use now.
        val single = KeyMenu.receiveCheck(false, 5, false) ?: ""
        assertTrue(single.contains("Receive #5") && single.contains("Address 6") && !single.contains("Verify address"))
        assertTrue(single.contains("On the KEY: Bitcoin > Receive (then Single-sig, if it asks)"))
        assertTrue((KeyMenu.receiveCheck(false, 0, false) ?: "").contains("Address 1 here is Receive #0 there"))
        assertNotNull(KeyMenu.receiveCheck(false, 99, false)); assertNull(KeyMenu.receiveCheck(false, 100, false))
        val multi = KeyMenu.receiveCheck(true, 5, false) ?: ""
        assertTrue(multi.contains("On the KEY: Bitcoin > Receive > Verify address, then scan this code") && multi.contains("a tick and receive address #5 of this wallet") && !multi.contains("Yours:"))
        assertNotNull(KeyMenu.receiveCheck(true, 250, false))
    }

    /** The "On your KEY" strip (#164 section 4): the table in the issue, row for row. The same checks as the iPhone app's. */
    @Test fun theVaultStrips() {
        fun names(p: KeyMenu.Prompt) = KeyMenu.steps(p).map { it.name }
        assertEquals(listOf("CHANGE ENTRY", "Hold ENTER"), names(KeyMenu.Prompt.ChangeEntry)); assertEquals(listOf("pencil", "enter"), KeyMenu.steps(KeyMenu.Prompt.ChangeEntry).map { it.icon })
        assertEquals(listOf("NEW ENTRY", "Hold ENTER"), names(KeyMenu.Prompt.NewEntry)); assertEquals(listOf("plus", "enter"), KeyMenu.steps(KeyMenu.Prompt.NewEntry).map { it.icon })
        assertEquals(listOf("SEALED FOLDER", "Press ENTER"), names(KeyMenu.Prompt.Folder)); assertEquals(null, KeyMenu.then(KeyMenu.Prompt.Folder))
        assertEquals(listOf("VAULT", "PIN in"), names(KeyMenu.Prompt.Backup)); assertEquals("YOUR KEY NEEDS", KeyMenu.label(KeyMenu.Prompt.Backup)); assertEquals(null, KeyMenu.then(KeyMenu.Prompt.Backup))
        assertEquals(listOf("Favilla button", "Its code"), names(KeyMenu.Prompt.Computer)); assertEquals("ON THE COMPUTER", KeyMenu.label(KeyMenu.Prompt.Computer))
        // VAULT is the Favilla vault symbol, never a padlock (firmware issue #173).
        assertEquals(listOf("modevault", "enter"), KeyMenu.steps(KeyMenu.Prompt.Folder).map { it.icon }); assertEquals(listOf("modevault", "pin"), KeyMenu.steps(KeyMenu.Prompt.Backup).map { it.icon })
        for (p in KeyMenu.Prompt.values()) assertEquals(false, KeyMenu.steps(p).any { it.icon == "lock" })
        assertEquals("check it shows example-bank.com", KeyMenu.then(KeyMenu.Prompt.ChangeEntry, "example-bank.com")); assertEquals("check the site it shows", KeyMenu.then(KeyMenu.Prompt.NewEntry))
        assertEquals("On your KEY: CHANGE ENTRY, then Hold ENTER. Then check it shows a.com.", KeyMenu.spoken(KeyMenu.Prompt.ChangeEntry, "a.com"))
    }

    @Test fun theStrip() {
        // The strips for a KEY before 11iu (iu11 = false); drop11iu holds the ones in use now.
        fun names(r: KeyMenu.Route, g: Boolean = true) = KeyMenu.steps(r, g, false).joinToString(">") { it.name }
        fun icons(r: KeyMenu.Route, g: Boolean = true) = KeyMenu.steps(r, g, false).joinToString(",") { it.icon }
        assertEquals("Bitcoin>Wallets>Single-sig>Send addresses", names(KeyMenu.Route.ScanPrivate)); assertEquals("bitcoin,wallets,key,keyshield", icons(KeyMenu.Route.ScanPrivate))
        assertEquals("Bitcoin>Wallets>Single-sig>Watch-only key", names(KeyMenu.Route.ScanXpub)); assertEquals("bitcoin,wallets,key,eye", icons(KeyMenu.Route.ScanXpub))
        assertEquals("Bitcoin>Wallets>Set up multisig>1 Share this KEY", names(KeyMenu.Route.MultiShare)); assertEquals("bitcoin,wallets,setup,qr", icons(KeyMenu.Route.MultiShare))
        assertEquals("Bitcoin>Wallets>Set up multisig>2 Add the wallet", names(KeyMenu.Route.MultiAdd)); assertEquals("bitcoin,wallets,setup,scan", icons(KeyMenu.Route.MultiAdd))
        assertEquals("Bitcoin>Wallets>Set up multisig>3 Check it", names(KeyMenu.Route.MultiCheck)); assertEquals("bitcoin,wallets,setup,verify", icons(KeyMenu.Route.MultiCheck))
        assertEquals("Bitcoin>Receive>Verify address", names(KeyMenu.Route.ReceiveMultisig)); assertEquals("bitcoin,receive,verify", icons(KeyMenu.Route.ReceiveMultisig))
        assertEquals("Bitcoin>Receive", names(KeyMenu.Route.ReceiveSingle)); assertEquals("bitcoin,receive", icons(KeyMenu.Route.ReceiveSingle))
        assertEquals("Bitcoin>Sign", names(KeyMenu.Route.Sign)); assertEquals("bitcoin,sign", icons(KeyMenu.Route.Sign))
        assertEquals("choose 0 to 99", KeyMenu.then(KeyMenu.Route.ScanPrivate)); assertEquals("choose 100 to 199", KeyMenu.then(KeyMenu.Route.ScanPrivate, "100 to 199"))
        assertEquals("find Receive #5 and compare", KeyMenu.then(KeyMenu.Route.ReceiveSingle, receive = 5, iu11 = false))
        assertEquals("scan this address", KeyMenu.then(KeyMenu.Route.ReceiveMultisig)); assertEquals("scan this code", KeyMenu.then(KeyMenu.Route.Sign))
        for (r in listOf(KeyMenu.Route.ScanXpub, KeyMenu.Route.MultiShare, KeyMenu.Route.MultiAdd, KeyMenu.Route.MultiCheck)) assertNull(KeyMenu.then(r))
        assertEquals("Bitcoin>Wallets>Join a multisig", names(KeyMenu.Route.MultiShare, false)); assertEquals("Bitcoin>Wallets>Import multisig", names(KeyMenu.Route.MultiAdd, false))
        assertEquals("Bitcoin>Wallets>Single-sig>Export watch-only", names(KeyMenu.Route.ScanXpub, false)); assertEquals("Bitcoin>Receive>Verify address", names(KeyMenu.Route.MultiCheck, false))
        assertEquals("On your KEY: Bitcoin, then Receive. Then find Receive #5 and compare.", KeyMenu.spoken(KeyMenu.Route.ReceiveSingle, receive = 5, iu11 = false))
        assertTrue(KeyMenu.Route.values().all { KeyMenu.steps(it).size >= 2 && KeyMenu.steps(it).first().name == "Bitcoin" })
    }

    @Test fun noRowIsCalledExportCosignerKey() {
        val all = listOf(KeyMenu.shareThisKey, KeyMenu.addTheWallet, KeyMenu.watchOnlyKey, KeyMenu.sendAddresses())
        assertTrue(all.none { it.lowercase().contains("cosigner") })
        assertTrue(KeyMenu.GUIDED && KeyMenu.shareThisKey.endsWith("1 Share this KEY"))
    }

    /** A login's page (firmware issue #167). The same checks as the iPhone app's. */
    @Test fun theOldPasswordsThreeAnswers() {
        val O = KeyMenu.OldCopy
        assertEquals("DID THE NEW PASSWORD WORK?", O.cardTitle(1)); assertEquals("DID THE NEW PASSWORDS WORK?", O.cardTitle(2))
        assertEquals(listOf("Test it", "No", "It works"), listOf(O.TEST, O.NO, O.WORKS))
        assertEquals("Test it first. If the site takes the new password, tap It works. If not, tap No and the old one goes back.", O.HINT)
        assertEquals("Go back to the old password?", O.ASK_BACK); assertEquals("The new one is removed from the KEY.", O.ASK_BACK_MORE)
        assertEquals("Update your KEY to do this from the phone. On the KEY: open the old login in PASSWORDS, press DOWN for MORE, then PUT THIS ONE BACK.", O.NEEDS_UPDATE)
        assertEquals("This is the only password left for this site.", O.ONLY_ONE); assertEquals("PUT IT BACK", O.PUT_IT_BACK)
        assertEquals("The old password stays on the KEY, marked old.", O.DELETE_KEEPS_OLD)
        assertEquals("example.com", O.siteOf("example.com (old)")); assertEquals("example.com", O.siteOf("example.com"))
        // the bytes
        assertEquals(0x60, AppChannel.C_PW_PUT_BACK)
        assertArrayEquals(ByteArray(8) { 7 }, AppChannel.pwPutBackBody(ByteArray(8) { 7 }))
        assertNull(AppChannel.pwPutBackBody(ByteArray(7)))
        assertEquals(O.NEEDS_UPDATE, AppChannel.pwPutBackAck(0x07))
        assertTrue(AppChannel.pwPutBackAck(0x05).contains("locked"))
        assertFalse(AppChannel.C_PW_PUT_BACK in AppChannel.encryptedRequests)
    }

    @Test fun anOldCopyWithNoLoginIsARowAndNotWaiting() {
        fun e(n: Int, site: String, user: String) = AppChannel.ListEntry(false, site, user, id = ByteArray(8) { n.toByte() })
        val login = e(1, "example.com", "you"); val old = e(2, "example.com (old)", "you")
        val orphan = e(3, "shop.example (old)", "me"); val otherUser = e(4, "example.com (old)", "someone")
        val all = listOf(login, old, orphan, otherUser)
        assertFalse(Accounts.isOrphan(old, all)); assertTrue(Accounts.isOrphan(orphan, all)); assertTrue(Accounts.isOrphan(otherUser, all)); assertFalse(Accounts.isOrphan(login, all))
        // the page: the login and the two copies with no login; the copy under its login is not a row
        assertEquals(listOf("example.com", "shop.example (old)", "example.com (old)"), Accounts.page(all).logins.map { it.site })
        // waiting: only a login that still has its copy. Never an orphan: "it works" there would delete the only password.
        val w = Accounts.waiting(all)
        assertEquals(1, w.size); assertSame(login, w[0].first); assertSame(old, w[0].second)
    }

    @Test fun aLoginsPage() {
        val L = KeyMenu.Login; val C = KeyMenu.ChangeLink
        assertEquals(listOf("Vault", "Codes", "Add a code", "Scan QR"), L.addCodePath)
        assertEquals("On your KEY: Vault, then Codes, then Add a code, then Scan QR.", L.addCodeSpoken)
        assertEquals(listOf("Sign in on the site and open its change password page.", "Tap the new password box. Choose Favilla, then New password for this site.", "Hold ENTER on your KEY. It makes the new password and saves it."), L.changeSteps(false))
        assertEquals(listOf("Sign in on the site and open its change password page.", "Come back to Favilla and choose Make the new password. Hold ENTER on your KEY: it makes the new password and saves it.", "Paste it into the site's new password box. Favilla copies it for 2 minutes."), L.changeSteps(true))
        assertEquals("Seen in a breach" to true, L.passwordState(true, true, 1)); assertEquals("Reused on another login" to true, L.passwordState(false, true, 3)); assertEquals("Weak" to true, L.passwordState(false, false, 1))
        assertEquals("Strong" to false, L.passwordState(false, false, 3)); assertEquals("Fair" to false, L.passwordState(false, false, 2)); assertEquals("Not scored" to false, L.passwordState(false, false, 0))
        assertEquals("Seen in one", L.breachState(true, true)); assertEquals("None found", L.breachState(false, true)); assertEquals("Not checked", L.breachState(false, false))
        assertEquals("Only example.com", L.websitesState("example.com", 1, 0)); assertEquals("2 websites, 1 passkey", L.websitesState("example.com", 2, 1))
        assertEquals("1 website, 2 passkeys", L.websitesState("example.com", 1, 2)); assertEquals("3 websites", L.websitesState("example.com", 3, 0))
        assertEquals("example.com", C.host("Example.com")); assertEquals("www.example.com", C.host("https://www.example.com/login?x=1"))
        assertEquals(null, C.host("Forge PC")); assertEquals(null, C.host("localhost")); assertEquals("a.com", C.host("a.com/../b")); assertEquals("a.com", C.host("user@evil.com@a.com"))
        assertEquals("https://example.com/.well-known/change-password", C.wellKnown("example.com")); assertEquals("https://example.com/", C.site("example.com"))
        assertEquals("https://example.com/.well-known/resource-that-should-not-exist-whose-status-code-should-not-be-200", C.madeUp("example.com"))
        assertEquals(true, C.served(200, 404)); assertEquals(false, C.served(200, 200)); assertEquals(false, C.served(404, 404)); assertEquals(false, C.served(200, null)); assertEquals(false, C.served(null, 404))
    }

    /** KEY drop 11iu (firmware issue #168): the table in the issue, row for row. Off until the owner has flashed it. */
    @Test fun drop11iu() {
        assertEquals(true, KeyMenu.IU11)
        fun names(r: KeyMenu.Route, iu: Boolean, guided: Boolean = true) = KeyMenu.steps(r, guided, iu).map { it.name }
        fun icons(r: KeyMenu.Route) = KeyMenu.steps(r, true, true).map { it.icon }
        assertEquals(listOf("Bitcoin", "Wallets", "Connect the app", "Addresses only"), names(KeyMenu.Route.ScanPrivate, true)); assertEquals(listOf("bitcoin", "wallets", "phone", "keyshield"), icons(KeyMenu.Route.ScanPrivate))
        assertEquals(listOf("Bitcoin", "Wallets", "Connect the app", "Watch-only key"), names(KeyMenu.Route.ScanXpub, true)); assertEquals(listOf("bitcoin", "wallets", "phone", "eye"), icons(KeyMenu.Route.ScanXpub))
        assertEquals(listOf("Bitcoin", "Receive", "Check an address"), names(KeyMenu.Route.ReceiveMultisig, true)); assertEquals(listOf("bitcoin", "receive", "verify"), icons(KeyMenu.Route.ReceiveMultisig))
        // Single-sig gets the same strip as multisig: the KEY scans the address.
        assertEquals(names(KeyMenu.Route.ReceiveMultisig, true), names(KeyMenu.Route.ReceiveSingle, true))
        assertEquals("scan this address", KeyMenu.then(KeyMenu.Route.ReceiveSingle, receive = 5, iu11 = true)); assertEquals("find Receive #5 and compare", KeyMenu.then(KeyMenu.Route.ReceiveSingle, receive = 5, iu11 = false))
        // Set up multisig is unchanged; without #163 its check is the renamed row.
        assertEquals(names(KeyMenu.Route.MultiShare, false), names(KeyMenu.Route.MultiShare, true)); assertEquals(names(KeyMenu.Route.MultiCheck, false), names(KeyMenu.Route.MultiCheck, true))
        assertEquals(listOf("Bitcoin", "Receive", "Check an address"), names(KeyMenu.Route.MultiCheck, true, guided = false))
        // Before 11iu nothing moves.
        assertEquals(listOf("Bitcoin", "Wallets", "Single-sig", "Send addresses"), names(KeyMenu.Route.ScanPrivate, false)); assertEquals(listOf("Bitcoin", "Receive"), names(KeyMenu.Route.ReceiveSingle, false))
        assertEquals("Settings > Phones > Pair a phone", KeyMenu.pairAPhone(true)); assertEquals("Settings > Network > Pair a phone", KeyMenu.pairAPhone(false))
        assertEquals("Settings > Phones > Forget phones", KeyMenu.forgetPhones(true)); assertEquals("Settings > Bluetooth > Forget phones", KeyMenu.forgetPhones(false))
        assertEquals("Bitcoin > Wallets > Connect the app > Addresses only", KeyMenu.sendAddresses(true)); assertEquals("Bitcoin > Wallets > Single-sig > Send addresses", KeyMenu.sendAddresses(false))
        val line = "Before a large payment, check this address on your KEY. On the KEY: Bitcoin > Receive > Check an address, then scan this code. The KEY should show It matches and receive address #5 of this wallet. If it shows Not found, do not send to it."
        assertEquals(line, KeyMenu.receiveCheck(false, 5, true)); assertEquals(line, KeyMenu.receiveCheck(true, 5, true))
        assertEquals(null, KeyMenu.receiveCheck(false, 1000, true)); assertEquals(999L, KeyMenu.lastReceiveOnKey(true)); assertEquals(99L, KeyMenu.lastReceiveOnKey(false))
        assertEquals("On your KEY: Bitcoin, then Receive, then Check an address. Then scan this address.", KeyMenu.spoken(KeyMenu.Route.ReceiveSingle, receive = 5, iu11 = true))
        // What this build says, with no word on which KEY: the 11iu names.
        assertEquals("Bitcoin > Wallets > Connect the app > Watch-only key", KeyMenu.watchOnlyKey); assertEquals("Settings > Phones > Pair a phone", KeyMenu.pairAPhone())
        assertEquals(listOf("Bitcoin", "Receive", "Check an address"), KeyMenu.steps(KeyMenu.Route.ReceiveSingle).map { it.name })
    }

    /** Asking to turn AutoFill on (firmware issue #176): the same words as the iPhone app's. */
    @Test fun askingForAutoFill() {
        val A = KeyMenu.AutoFill
        assertEquals("Let Favilla fill passwords", A.TITLE); assertEquals("A sign-in box then offers Favilla, and a press on your KEY fills it.", A.LINE)
        assertEquals("TURN ON", A.TURN_ON); assertEquals("Not now", A.NOT_NOW)
        assertEquals("AutoFill is off", A.ROW_TITLE); assertEquals("Don't show this again", A.ROW_HIDE)
        assertEquals("Favilla fills passwords on this iPhone.", A.done(false)); assertEquals("Favilla fills passwords on this phone.", A.done(true))
        assertEquals(listOf("Password boxes", "Passkeys", "Chrome"), A.items(true).map { it.first })
        assertEquals(listOf("In apps and browsers", "Sign in without a password", "Autofill using another service"), A.items(true).map { it.second })
        assertEquals(listOf("Passwords and passkeys"), A.items(false).map { it.first })
    }

    /** The connection (firmware issue #180): the same words as the iPhone app's, and what counts as the KEY on Wi-Fi. */
    @Test fun theConnection() {
        val C = KeyMenu.Connection
        assertEquals("Bluetooth", C.BLUETOOTH); assertEquals("Wi-Fi", C.WIFI)
        assertEquals("Your KEY is on Wi-Fi.", C.ON_WIFI); assertEquals("Not found over Bluetooth. Is your KEY on Wi-Fi?", C.MAYBE_WIFI); assertEquals("USE WI-FI", C.USE_WIFI)
        assertTrue(C.isKey(200, "{\"ok\":true,\"unlocked\":false}")); assertTrue(C.isKey(200, "{\"ok\":true,\"unlocked\":true,\"x\":1}"))
        assertFalse(C.isKey(404, "{\"ok\":true,\"unlocked\":false}")); assertFalse(C.isKey(200, "<html>router</html>")); assertFalse(C.isKey(200, "{\"ok\":true}"))
        assertFalse(C.isKey(200, "{\"ok\":true,\"unlocked\":false}" + " ".repeat(400)))
    }

    /** Settings (firmware issue #180): the same words as the iPhone app's. */
    @Test fun theSettingsPage() {
        val S = KeyMenu.Settings
        assertEquals(listOf("Settings", "Done", "Favilla KEY", "Paired with this phone", "No KEY yet", "Pair one to get started", "PAIR MY KEY"), listOf(S.TITLE, S.DONE, S.KEY_NAME, S.PAIRED, S.NO_KEY, S.NO_KEY_LINE, S.PAIR))
        assertEquals(listOf("PASSWORDS", "NOSTR", "HELP"), listOf(S.PASSWORDS, S.NOSTR, S.HELP))
        assertEquals(listOf("AutoFill", "Vault backup", "Computers", "Connection", "Connect apps", "Ring for calls", "Setup guide", "Troubleshooting", "Privacy policy"),
            listOf(S.AUTOFILL, S.BACKUP, S.COMPUTERS, S.CONNECTION, S.CONNECT_APPS, S.RING, S.GUIDE, S.TROUBLESHOOTING, S.PRIVACY))
        assertEquals("https://favillakey.io/start/", S.GUIDE_URL)
        assertEquals(listOf("On", "Off", "Turn on", "Never", "None"), listOf(S.ON, S.OFF, S.TURN_ON, S.NEVER, S.NONE))
        assertEquals("None", S.computers(0)); assertEquals("2", S.computers(2))
        assertEquals(listOf("Your KEY", "Find my KEY", "Switch mode"), listOf(S.YOUR_KEY, S.FIND, S.SWITCH_MODE))
        assertEquals("Everything goes over the app's own locked link. Other apps on this phone can't ask your KEY for anything.", S.LOCKED_LINK)
        assertEquals(listOf("Forget this KEY", "Your logins stay on the KEY. You can pair it again any time.", "Forget this KEY?", "This phone will no longer reach your KEY until you pair it again.", "Tap again to forget"),
            listOf(S.FORGET, S.FORGET_LINE, S.FORGET_ASK, S.FORGET_ASK_LINE, S.FORGET_AGAIN))
        assertEquals("If something isn't working, send these to support. They never hold a password or a message.", S.TROUBLE_LINE)
        assertEquals(listOf("LOGS", "Last sign-in", "Bluetooth", "Connect apps and calls", "Secure chat"), listOf(S.LOGS, S.LAST_SIGN_IN, S.BLUETOOTH_LOG, S.APPS_LOG, S.CHAT_LOG))
        assertEquals(listOf("COPY ALL LOGS", "COPIED", "EMAIL SUPPORT", "support@favillakey.io", "Favilla app: help"), listOf(S.COPY_ALL, S.COPIED, S.EMAIL, S.SUPPORT, S.EMAIL_SUBJECT))
        assertEquals("The logs are not put in the email. To send them, copy them first and paste them in.", S.EMAIL_LINE)
    }
}
