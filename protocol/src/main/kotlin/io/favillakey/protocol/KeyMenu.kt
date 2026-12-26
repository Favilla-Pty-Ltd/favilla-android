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

    enum class Row { Share, Add, Watch }

    /** The KEY shows its key for a multisig (the first of its pages is the one to scan). */
    val shareThisKey: String get() = path(GUIDED, Row.Share)
    /** The KEY scans the wallet the app shows, and keeps it. */
    val addTheWallet: String get() = path(GUIDED, Row.Add)
    /** The KEY shows its single-sig account key (xpub). */
    val watchOnlyKey: String get() = path(GUIDED, Row.Watch)
    /** Unchanged by #163. */
    const val SEND_ADDRESSES = "Bitcoin > Wallets > Single-sig > Send addresses"

    /** The last single-sig receive address the KEY's own Receive page goes to (Receive #99). */
    const val LAST_RECEIVE_ON_KEY = 99L

    /** How to check a receive address on the KEY (firmware issue #164 section 4, 26 Dec 2026).
     *  [index] is the wallet's own, from 0: the app shows it as "Address index+1", the KEY as
     *  "Receive #index". Receive > Verify address is for a multisig only: the KEY has that row only
     *  once a multisig wallet is added, and it refuses a single-sig address. Null where the KEY
     *  cannot show the address. The multisig line names no words from the KEY's answer: it reads
     *  "Yours: Receive #5" before #163 and "It matches / Receive address #5 of" with it; both show a
     *  tick, or a cross for an address that is not the wallet's. The same words as the iPhone app's KeyMenu.receiveCheck. */
    fun receiveCheck(multisig: Boolean, index: Long): String? {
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
        Prompt.Folder -> listOf(Step("SEALED FOLDER", "lock"), Step("Press ENTER", "enter"))      // the KEY's page: SEALED FOLDER, Open it?
        Prompt.Backup -> listOf(Step("VAULT", "modevault"), Step("PIN in", "pin"))
        Prompt.Computer -> listOf(Step("Favilla button", "puzzle"), Step("Its code", "qr"))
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
    fun steps(r: Route, guided: Boolean = GUIDED): List<Step> {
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
    fun then(r: Route, batch: String = "0 to 99", receive: Long = 0): String? = when (r) {
        Route.ScanPrivate -> "choose $batch"
        Route.ReceiveMultisig -> "scan this address"
        Route.ReceiveSingle -> "find Receive #$receive and compare"
        Route.Sign -> "scan this code"
        else -> null
    }

    /** The whole strip as one sentence, for TalkBack. */
    fun spoken(r: Route, batch: String = "0 to 99", receive: Long = 0): String {
        val t = then(r, batch, receive)
        return "On your KEY: " + steps(r).joinToString(", then ") { it.name } + (if (t != null) ". Then $t" else "") + "."
    }

    fun path(guided: Boolean, row: Row): String = when (row) {
        Row.Share -> if (guided) "Bitcoin > Wallets > Set up multisig > 1 Share this KEY" else "Bitcoin > Wallets > Join a multisig"
        Row.Add -> if (guided) "Bitcoin > Wallets > Set up multisig > 2 Add the wallet" else "Bitcoin > Wallets > Import multisig"
        Row.Watch -> if (guided) "Bitcoin > Wallets > Single-sig > Watch-only key" else "Bitcoin > Wallets > Single-sig > Export watch-only"
    }
}
