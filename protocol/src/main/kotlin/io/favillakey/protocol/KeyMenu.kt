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

    fun path(guided: Boolean, row: Row): String = when (row) {
        Row.Share -> if (guided) "Bitcoin > Wallets > Set up multisig > 1 Share this KEY" else "Bitcoin > Wallets > Join a multisig"
        Row.Add -> if (guided) "Bitcoin > Wallets > Set up multisig > 2 Add the wallet" else "Bitcoin > Wallets > Import multisig"
        Row.Watch -> if (guided) "Bitcoin > Wallets > Single-sig > Watch-only key" else "Bitcoin > Wallets > Single-sig > Export watch-only"
    }
}
