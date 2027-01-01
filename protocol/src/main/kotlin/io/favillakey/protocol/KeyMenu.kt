// KeyMenu.kt - where things are on the KEY's BITCOIN menu, in one place.
// = BitcoinCore/Sources/FavillaBitcoin/KeyMenu.swift in the iPhone app; the same words and the same tests.
//
// The app sends people to KEY menus by name, and a wrong name is a dead end:
// until 26 Dec 2026 both apps said "Export cosigner key", a row the KEY has
// not had since 29 Oct (firmware issue #164). Every page that names one of
// these rows takes the words from here, and the tests hold them to the KEY's
// own row titles (src/multisig_ui.inc).
//
// GUIDED chooses between the two menus a KEY can have:
//   true   the KEY with firmware issue #163 (branch bitcoin-menus): Wallets >
//          Set up multisig > 1 Share this KEY / 2 Add the wallet / 3 Check it,
//          and Single-sig > Watch-only key
//   false  the KEY before it: Wallets > Join a multisig / Import multisig,
//          and Single-sig > Export watch-only
// A build must not reach anyone whose KEY has the other menu.

package io.favillakey.protocol

object KeyMenu {
    const val GUIDED = true

    /**
     * KEY drop 11iu (firmware issue #168, 27 Dec 2026): Settings > Phones, Receive > Check an address (any wallet,
     * single-sig too), Wallets > Connect the app > Addresses only / Watch-only key. False: the names KEYs have
     * before it. Turn it on only once the owner says 11iu is on his KEY, and never let a build with it on reach
     * anyone whose KEY has the other menus. The same switch as `KeyMenu.connect` in the iPhone app.
     */
    const val IU11 = true   // 29 Dec 2026: the owner has 11iu (c04f51e6) on his KEY

    /** Where the KEY pairs a phone, forgets phones, and how far Check an address looks. */
    fun pairAPhone(iu11: Boolean = IU11): String = if (iu11) "Settings > Phones > Pair a phone" else "Settings > Network > Pair a phone"
    fun forgetPhones(iu11: Boolean = IU11): String = if (iu11) "Settings > Phones > Forget phones" else "Settings > Bluetooth > Forget phones"
    /** The KEY's Check an address looks through the first 1000 addresses of each wallet (index 0 to 999). */
    const val LAST_CHECKED_ON_KEY = 999L
    /** The last receive address of a single-sig wallet the app can send someone to the KEY to check. */
    fun lastReceiveOnKey(iu11: Boolean = IU11): Long = if (iu11) LAST_CHECKED_ON_KEY else LAST_RECEIVE_ON_KEY

    enum class Row { Share, Add, Watch }

    /** The KEY shows its key for a multisig (the first of its pages is the one to scan). */
    val shareThisKey: String get() = path(GUIDED, Row.Share)
    /** The KEY scans the wallet the app shows, and keeps it. */
    val addTheWallet: String get() = path(GUIDED, Row.Add)
    /** The KEY shows its single-sig account key (xpub). */
    val watchOnlyKey: String get() = if (IU11) "Bitcoin > Wallets > Connect the app > Watch-only key" else path(GUIDED, Row.Watch)
    /** Unchanged by #163; renamed by 11iu. */
    fun sendAddresses(iu11: Boolean = IU11): String = if (iu11) "Bitcoin > Wallets > Connect the app > Addresses only" else "Bitcoin > Wallets > Single-sig > Send addresses"
    /** The row's own name, for a sentence. */
    fun sendAddressesRow(iu11: Boolean = IU11): String = if (iu11) "Connect the app > Addresses only" else "Send addresses"

    /** The last single-sig receive address the KEY's own Receive page goes to (Receive #99). */
    const val LAST_RECEIVE_ON_KEY = 99L

    /** How to check a receive address on the KEY (firmware issue #164 section 4, 26 Dec 2026).
     *  [index] is the wallet's own, from 0: the app shows it as "Address index+1", the KEY as
     *  "Receive #index". Receive > Verify address is for a multisig only: the KEY has that row only
     *  once a multisig wallet is added, and it refuses a single-sig address. Null where the KEY
     *  cannot show the address. The multisig line names no words from the KEY's answer: it reads
     *  "Yours: Receive #5" before #163 and "It matches / Receive address #5 of" with it; both show a
     *  tick, or a cross for an address that is not the wallet's. The same words as the iPhone app's KeyMenu.receiveCheck. */
    fun receiveCheck(multisig: Boolean, index: Long, iu11: Boolean = IU11): String? {
        // 11iu: one way for every wallet. The KEY scans the address and finds the wallet itself.
        if (iu11) {
            if (index > LAST_CHECKED_ON_KEY) return null
            return "Before a large payment, check this address on your KEY. On the KEY: Bitcoin > Receive > Check an address, then scan this code. The KEY should show It matches and receive address #$index of this wallet. If it shows Not found, do not send to it."
        }
        if (multisig) return "Before a large payment, check this address on your KEY. On the KEY: Bitcoin > Receive > Verify address, then scan this code. The KEY should show a tick and receive address #$index of this wallet. If it shows a cross, do not use the address."
        if (index > LAST_RECEIVE_ON_KEY) return null
        return "Before a large payment, check this address on your KEY. On the KEY: Bitcoin > Receive (then Single-sig, if it asks). Move to Receive #$index and compare it with this address. The KEY counts from 0, so Address ${index + 1} here is Receive #$index there."
    }

    // The "On your KEY" strip (firmware issue #164, section 4). = KeyMenu.steps, then and spoken in the iPhone app.

    /** One menu step on the KEY: the row's own name, and its icon by the name the KEY's own icon
     *  files have (firmware docs/brand/menu). The app draws one tile a step. */
    data class Step(val name: String, val icon: String)

    /** Where a Bitcoin page sends someone on the KEY. */
    enum class Route { ScanPrivate, ScanXpub, MultiShare, MultiAdd, MultiCheck, ReceiveMultisig, ReceiveSingle, Sign }

    /**
     * VAULT (firmware issue #165): what a VAULT page shows of the KEY. Not a menu path: the page the KEY puts
     * up and the press it waits for. The names are the app's own earlier words; the icons are stand-ins until
     * the KEY has VAULT icons of its own.
     */
    enum class Prompt { ChangeEntry, NewEntry, Folder, Backup, Computer }

    fun label(p: Prompt): String = when (p) { Prompt.Backup -> "YOUR KEY NEEDS"; Prompt.Computer -> "ON THE COMPUTER"; else -> "ON YOUR KEY" }
    fun steps(p: Prompt): List<Step> = when (p) {
        Prompt.ChangeEntry -> listOf(Step("CHANGE ENTRY", "pencil"), Step("Hold ENTER", "enter"))
        Prompt.NewEntry -> listOf(Step("NEW ENTRY", "plus"), Step("Hold ENTER", "enter"))
        Prompt.Folder -> listOf(Step("SEALED FOLDER", "modevault"), Step("Press ENTER", "enter"))      // the KEY's page: SEALED FOLDER, Open it?
        // VAULT itself is the Favilla vault symbol, never a padlock (firmware issue #173, KEY 11jb): the padlock
        // is kept for what is locked or sealed. The Sealed folder page comes up in VAULT, so its step too.
        Prompt.Backup -> listOf(Step("VAULT", "modevault"), Step("PIN in", "pin"))
        Prompt.Computer -> listOf(Step("Favilla button", "browser"), Step("Its code", "qr"))
    }
    /** What follows "Then", or null. [site] is the site the KEY's page should name. */
    fun then(p: Prompt, site: String = ""): String? = when (p) {
        Prompt.ChangeEntry, Prompt.NewEntry -> if (site.isEmpty()) "check the site it shows" else "check it shows $site"
        else -> null
    }
    fun spoken(p: Prompt, site: String = ""): String {
        val head = when (p) { Prompt.Computer -> "On the computer: "; Prompt.Backup -> "Your KEY needs: "; else -> "On your KEY: " }
        val t = then(p, site)
        return head + steps(p).joinToString(", then ") { it.name } + (if (t != null) ". Then $t" else "") + "."
    }

    /** The steps, in the KEY's own order. The last one is where the KEY is left. */
    fun steps(r: Route, guided: Boolean = GUIDED, iu11: Boolean = IU11): List<Step> {
        if (iu11) {
            val btc = Step("Bitcoin", "bitcoin"); val wallets = Step("Wallets", "wallets"); val app = Step("Connect the app", "phone")
            val check = listOf(btc, Step("Receive", "receive"), Step("Check an address", "verify"))
            when (r) {
                Route.ScanPrivate -> return listOf(btc, wallets, app, Step("Addresses only", "keyshield"))
                Route.ScanXpub -> return listOf(btc, wallets, app, Step("Watch-only key", "eye"))
                Route.ReceiveMultisig, Route.ReceiveSingle -> return check
                Route.MultiCheck -> if (!guided) return check
                else -> {}
            }
        }
        val btc = Step("Bitcoin", "bitcoin"); val wallets = Step("Wallets", "wallets"); val single = Step("Single-sig", "key")
        val setup = Step("Set up multisig", "setup"); val receive = Step("Receive", "receive")
        return when (r) {
            Route.ScanPrivate -> listOf(btc, wallets, single, Step("Send addresses", "keyshield"))
            Route.ScanXpub -> listOf(btc, wallets, single, Step(if (guided) "Watch-only key" else "Export watch-only", "eye"))
            Route.MultiShare -> if (guided) listOf(btc, wallets, setup, Step("1 Share this KEY", "qr")) else listOf(btc, wallets, Step("Join a multisig", "qr"))
            Route.MultiAdd -> if (guided) listOf(btc, wallets, setup, Step("2 Add the wallet", "scan")) else listOf(btc, wallets, Step("Import multisig", "scan"))
            Route.MultiCheck -> if (guided) listOf(btc, wallets, setup, Step("3 Check it", "verify")) else listOf(btc, receive, Step("Verify address", "verify"))
            Route.ReceiveMultisig -> listOf(btc, receive, Step("Verify address", "verify"))
            Route.ReceiveSingle -> listOf(btc, receive)
            Route.Sign -> listOf(btc, Step("Sign", "sign"))
        }
    }

    /** What follows "Then" under the tiles, or null. [batch] is the KEY's own label for a batch of
     *  addresses ("0 to 99"); [receive] is the KEY's number for the address, from 0. */
    fun then(r: Route, batch: String = "0 to 99", receive: Long = 0, iu11: Boolean = IU11): String? = when (r) {
        Route.ScanPrivate -> "choose $batch"
        Route.ReceiveMultisig -> "scan this address"
        Route.ReceiveSingle -> if (iu11) "scan this address" else "find Receive #$receive and compare"
        Route.Sign -> "scan this code"
        else -> null
    }

    /** The whole strip as one sentence, for TalkBack. */
    fun spoken(r: Route, batch: String = "0 to 99", receive: Long = 0, iu11: Boolean = IU11): String {
        val t = then(r, batch, receive, iu11)
        return "On your KEY: " + steps(r, GUIDED, iu11).joinToString(", then ") { it.name } + (if (t != null) ". Then $t" else "") + "."
    }

    fun path(guided: Boolean, row: Row): String = when (row) {
        Row.Share -> if (guided) "Bitcoin > Wallets > Set up multisig > 1 Share this KEY" else "Bitcoin > Wallets > Join a multisig"
        Row.Add -> if (guided) "Bitcoin > Wallets > Set up multisig > 2 Add the wallet" else "Bitcoin > Wallets > Import multisig"
        Row.Watch -> if (guided) "Bitcoin > Wallets > Single-sig > Watch-only key" else "Bitcoin > Wallets > Single-sig > Export watch-only"
    }

    // ---- Settings (firmware issue #180). = KeyMenu.Settings in the iPhone app.

    object Settings {
        const val TITLE = "Settings"
        const val DONE = "Done"
        const val KEY_NAME = "Favilla KEY"
        const val PAIRED = "Paired with this phone"
        const val NO_KEY = "No KEY yet"
        const val NO_KEY_LINE = "Pair one to get started"
        const val PAIR = "PAIR MY KEY"
        const val PASSWORDS = "PASSWORDS"; const val NOSTR = "NOSTR"; const val HELP = "HELP"
        const val AUTOFILL = "AutoFill"; const val BACKUP = "Vault backup"; const val COMPUTERS = "Computers"
        const val CONNECTION = "Connection"; const val CONNECT_APPS = "Connect apps"; const val RING = "Ring for calls"
        const val GUIDE = "Setup guide"; const val TROUBLESHOOTING = "Troubleshooting"; const val PRIVACY = "Privacy policy"
        const val GUIDE_URL = "https://favillakey.io/start/"
        const val ON = "On"; const val OFF = "Off"; const val TURN_ON = "Turn on"; const val NEVER = "Never"; const val NONE = "None"
        fun computers(n: Int): String = if (n <= 0) NONE else "$n"
        const val YOUR_KEY = "Your KEY"
        const val FIND = "Find my KEY"; const val SWITCH_MODE = "Switch mode"
        const val LOCKED_LINK = "Everything goes over the app's own locked link. Other apps on this phone can't ask your KEY for anything."
        const val FORGET = "Forget this KEY"
        const val FORGET_LINE = "Your logins stay on the KEY. You can pair it again any time."
        const val FORGET_ASK = "Forget this KEY?"
        const val FORGET_ASK_LINE = "This phone will no longer reach your KEY until you pair it again."
        const val FORGET_AGAIN = "Tap again to forget"
        const val TROUBLE_LINE = "If something isn't working, send these to support. They never hold a password or a message."
        const val LOGS = "LOGS"
        const val LAST_SIGN_IN = "Last sign-in"; const val BLUETOOTH_LOG = "Bluetooth"; const val APPS_LOG = "Connect apps and calls"; const val CHAT_LOG = "Secure chat"
        const val COPY_ALL = "COPY ALL LOGS"; const val COPIED = "COPIED"; const val EMAIL = "EMAIL SUPPORT"
        const val SUPPORT = "support@favillakey.io"
        const val EMAIL_LINE = "The logs are not put in the email. To send them, copy them first and paste them in."
        const val EMAIL_SUBJECT = "Favilla app: help"
    }

    // ---- the connection to the KEY for NOSTR (firmware issue #180). = KeyMenu.Connection in the iPhone app.

    object Connection {
        const val BLUETOOTH = "Bluetooth"
        const val WIFI = "Wi-Fi"
        /** The KEY answered on the local network. */
        const val ON_WIFI = "Your KEY is on Wi-Fi."
        /** Not found over Bluetooth, and the app cannot tell where it is. */
        const val MAYBE_WIFI = "Not found over Bluetooth. Is your KEY on Wi-Fi?"
        const val USE_WIFI = "USE WI-FI"
        /** The answer of the KEY's own heartbeat (`/api/link`): only that counts as the KEY. */
        fun isKey(status: Int, body: String): Boolean =
            status == 200 && body.length < 400 && body.contains("\"ok\":true") && body.contains("\"unlocked\":")
    }

    // ---- bringing passwords over from another app (firmware issue #177). = KeyMenu.Import in the iPhone app.

    object Import {
        const val TITLE = "Bring your passwords"
        const val LINE = "Straight from the password app you use now. No files."
        const val NOT_NOW = "Not now"
        const val FROM_APP = "From another app"
        const val FROM_FILE = "From a file"
        const val FILE_LINE = "A CSV export from the other app"
        /** Said first, before the owner exports anything. */
        const val NEED_VAULT = "First put your KEY in VAULT, with its PIN in."
        const val PASSKEYS = "Passkeys do not come across. Your KEY makes its own: sign in with the password, then add a new passkey on the site."
        const val STILL_THERE = "Your passwords are still in the old app. Check a few on your KEY and make a vault backup before you delete them there."
        const val FILE_STILL = "The file still has every password in it. Delete it."
        const val NO_APP = "No app on this phone offers its passwords this way. Use a file instead."
        /** The iPhone's way in: Apple makes the old app start it. */
        val iphoneSteps = listOf("Open Passwords", "Tap the three dots", "Export Data to Another App", "Choose Favilla")
        const val IPHONE_OTHERS = "1Password, Bitwarden and Chrome have their own export: look for Export in their settings."
        fun appLine(android: Boolean): String = if (android) "Pick the app and approve. Your KEY asks for its PIN once." else "The old app hands them to Favilla. Your KEY asks for its PIN once."
        private fun n(k: Int, one: String, many: String) = "$k " + (if (k == 1) one else many)
        /** What is about to go, in one or two sentences, before anything is sent. */
        fun summary(passwords: Int, codes: Int, already: Int, noFit: Int, noRoom: Int): String {
            var s = n(passwords, "login", "logins") + (if (codes > 0) " and " + n(codes, "sign-in code", "sign-in codes") else "") + " to bring."
            if (already > 0) s += " $already already on your KEY."
            if (noFit > 0) s += " " + (if (noFit == 1) "1 does not fit." else "$noFit do not fit.")
            if (noRoom > 0) s += " No room for $noRoom: your KEY holds 400."
            return s
        }
        fun passkeySites(k: Int): String = if (k == 1) "1 site had a passkey" else "$k sites had a passkey"
    }

    // ---- asking to turn AutoFill on (firmware issue #176). = KeyMenu.AutoFill in the iPhone app.

    object AutoFill {
        const val TITLE = "Let Favilla fill passwords"
        const val LINE = "A sign-in box then offers Favilla, and a press on your KEY fills it."
        const val TURN_ON = "TURN ON"
        const val NOT_NOW = "Not now"
        fun done(android: Boolean): String = "Favilla fills passwords on this " + (if (android) "phone." else "iPhone.")
        /** The row at the top of VAULT while it is off. */
        const val ROW_TITLE = "AutoFill is off"
        const val ROW_HIDE = "Don't show this again"
        /** What there is to turn on, in order. The iPhone has one thing; Android has up to three. */
        fun items(android: Boolean): List<Pair<String, String>> =
            if (android) listOf("Password boxes" to "In apps and browsers", "Passkeys" to "Sign in without a password", "Chrome" to "Autofill using another service")
            else listOf("Passwords and passkeys" to "In apps and in Safari")
    }

    // ---- a login's page (firmware issue #167). = KeyMenu.Login and KeyMenu.ChangeLink in the iPhone app.

    /** The old password the KEY keeps after a change, until the owner says whether the site took the new one
     *  (firmware issue #184). The same words in both apps. */
    object OldCopy {
        fun cardTitle(count: Int) = if (count == 1) "DID THE NEW PASSWORD WORK?" else "DID THE NEW PASSWORDS WORK?"
        const val TEST = "Test it"
        const val NO = "No"
        const val WORKS = "It works"
        const val HINT = "Test it first. If the site takes the new password, tap It works. If not, tap No and the old one goes back."
        const val ASK_BACK = "Go back to the old password?"
        const val ASK_BACK_MORE = "The new one is removed from the KEY."
        const val ASK_BACK_YES = "Go back to the old one"
        fun backOnKey(site: String) = "The KEY shows OLD PASSWORD for $site, \"Use the old password again\". Hold ENTER there."
        const val BACK_DONE = "The old password is back on your KEY. The new one is gone."
        fun worksOnKey(site: String) = "The KEY shows DELETE ENTRY for $site. Hold ENTER there to let the old password go."
        const val WORKS_DONE = "The old password is gone from your KEY."
        /** A KEY before 11jk has no PW_PUT_BACK. */
        const val NEEDS_UPDATE = "Update your KEY to do this from the phone. On the KEY: open the old login in PASSWORDS, press DOWN for MORE, then PUT THIS ONE BACK."
        /** An old copy whose login is gone: it holds the only password. */
        const val ONLY_ONE = "This is the only password left for this site."
        const val PUT_IT_BACK = "PUT IT BACK"
        const val ONLY_ONE_MORE = "The login it was kept for has been deleted. Put it back and it is the login for this site again, without the \"(old)\"."
        const val PUT_BACK_DONE = "It is the login for this site again."
        /** Said before a login that still has an old copy is deleted. */
        const val DELETE_KEEPS_OLD = "The old password stays on the KEY, marked old."
        /** The site of an old copy, less the tag. */
        fun siteOf(old: String) = old.removeSuffix(" (old)")
    }

    object Login {
        /** Where the KEY scans a site's two-factor QR. */
        val addCodePath = listOf("Vault", "Codes", "Add a code", "Scan QR")
        val addCodeSpoken: String get() = "On your KEY: " + addCodePath.joinToString(", then ") + "."
        val addCodeSteps = listOf("On the site, turn on two-factor with an authenticator app.", "Scan the QR code it shows with your KEY.")
        /** Change password goes through the site first. The iPhone's way in is its sign-in sheet. This app has no
         *  new password from a form yet (PARITY.md), so its steps go by the app: the KEY makes the password, the
         *  app copies it, the owner pastes it into the site. */
        fun changeSteps(android: Boolean): List<String> = if (android) listOf(
            "Sign in on the site and open its change password page.",
            "Come back to Favilla and choose Make the new password. Hold ENTER on your KEY: it makes the new password and saves it.",
            "Paste it into the site's new password box. Favilla copies it for 2 minutes.")
        else listOf(
            "Sign in on the site and open its change password page.",
            "Tap the new password box. Choose Favilla, then New password for this site.",
            "Hold ENTER on your KEY. It makes the new password and saves it.")
        const val KEEPS_OLD = "The KEY keeps the old one until the new one works"
        const val FOOT = "Nothing changes until you hold ENTER on the KEY"
        /** Under "Change password": what is wrong (urgent), or how good it is. `strength` is the KEY's 0 to 3. */
        fun passwordState(breached: Boolean, reused: Boolean, strength: Int): Pair<String, Boolean> = when {
            breached -> "Seen in a breach" to true
            reused -> "Reused on another login" to true
            strength == 1 -> "Weak" to true
            else -> (if (strength == 3) "Strong" else if (strength == 2) "Fair" else "Not scored") to false
        }
        fun breachState(breached: Boolean, checked: Boolean): String = if (breached) "Seen in one" else if (checked) "None found" else "Not checked"
        fun websitesState(site: String, websites: Int, passkeys: Int): String {
            val w = if (websites <= 1) (if (passkeys == 0) "Only $site" else "1 website") else "$websites websites"
            return if (passkeys == 0) w else "$w, $passkeys passkey" + (if (passkeys == 1) "" else "s")
        }
    }

    /** OPEN on the Change password page: the site's own change-password address where it serves one, else the site. */
    object ChangeLink {
        fun host(site: String): String? {
            var s = site.trim().lowercase()
            for (p in listOf("https://", "http://")) if (s.startsWith(p)) s = s.substring(p.length)
            s = s.takeWhile { it != '/' && it != '?' && it != '#' }
            s = s.substringAfterLast('@')
            if (!s.contains('.') || s.startsWith('.') || s.endsWith('.')) return null
            if (!s.all { it.isLetterOrDigit() || it == '.' || it == '-' || it == ':' }) return null
            return s
        }
        fun site(host: String) = "https://$host/"
        fun wellKnown(host: String) = "https://$host/.well-known/change-password"
        /** A path no site has: a site that answers "found" to it answers "found" to anything. */
        fun madeUp(host: String) = "https://$host/.well-known/resource-that-should-not-exist-whose-status-code-should-not-be-200"
        /** The two answers' status codes after redirects; null for no answer. */
        fun served(wellKnown: Int?, madeUp: Int?): Boolean =
            wellKnown != null && madeUp != null && wellKnown in 200..299 && madeUp !in 200..299
    }
}
