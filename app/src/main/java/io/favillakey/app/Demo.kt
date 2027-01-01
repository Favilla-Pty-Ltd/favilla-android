// Demo.kt - sample data with no KEY, for the screenshots CI prints and for
// looking at a screen without a KEY on the desk. Debug builds only:
//   adb shell am start -n io.favillakey.app/.MainActivity --es demo vault
// The same sample accounts as the iPhone app's Demo (Shared/KeyLink.swift).
package io.favillakey.app

import io.favillakey.protocol.Accounts
import io.favillakey.protocol.AppChannel

object Demo {
    /** The sample run's name, or null in a real run. */
    var mode: String? = null

    private fun entry(n: Int, site: String, user: String, raw: Int, updated: Long = 1796169600, also: List<String>? = emptyList()) =
        AppChannel.ListEntry(false, site, user, health = AppChannel.Health(raw), id = ByteArray(8) { n.toByte() }, updated = updated, dated = true, websites = also, sited = true)
    private fun passkey(site: String, user: String, cred: Int, handle: Int) =
        AppChannel.ListEntry(true, site, user, credentialId = ByteArray(34) { cred.toByte() }, userHandle = ByteArray(16) { handle.toByte() })

    val accounts = listOf(
        entry(1, "example-bank.com", "you@example.com", 0x62),
        entry(2, "mail.example.com", "you@example.com", 0x52),
        entry(3, "shop.example.net", "you", 0x41),
        entry(4, "code.example.org", "you", 0xC7),
        entry(5, "news.example.com", "reader", 0x4F),
        entry(6, "cloud.example.io", "you@example.com", 0x47, also = listOf("login.example.io", "example-cloud.net")),
        // Two passkeys of one account beside its password, and an account that is a passkey only.
        passkey("cloud.example.io", "you@example.com", 0xA1, 1),
        passkey("cloud.example.io", "", 0xB2, 1),
        passkey("forum.example.org", "you", 0xC3, 2),
    )

    /** Sample apps for Settings > Connection > Sign for other apps. The keys are made up and open nothing. */
    fun signerApps(): List<io.favillakey.protocol.SignerApp> = if (mode != "settings-signer") emptyList() else listOf(
        io.favillakey.protocol.SignerApp("com.vitorpamplona.amethyst", "ab".repeat(32), "Amethyst", "01".repeat(32), "02".repeat(32), "03".repeat(32), 1798600000),
        io.favillakey.protocol.SignerApp("net.primal.android", "cd".repeat(32), "Primal", "04".repeat(32), "05".repeat(32), "06".repeat(32), 1798600000),
    )
    /** The sample accounts with a changed password waiting for its answer, and an old copy whose login is
     *  gone (firmware issue #184). */
    val accountsOld: List<AppChannel.ListEntry> get() = accounts +
        entry(8, "mail.example.com (old)", "you@example.com", 0x41) + entry(9, "forum.example.net (old)", "you", 0x41)

    fun apply(m: AppModel) {
        val name = mode ?: return
        m.paired = !name.startsWith("unpaired") && !name.startsWith("pair")
        m.life = if (name.contains("nostr")) 3 else if (m.paired) 2 else 0
        if (name.startsWith("settings-nostr")) m.route = "bluetooth"
        m.entries = accounts
        m.loaded = true
        when {
            name.startsWith("home") || name.startsWith("unpaired") -> m.screen = Screen.Home
            // The hand-over page, waiting for NOSTR over Bluetooth with the KEY on Wi-Fi (firmware issue #180).
            // (switchTo is set by MainActivity: it is declared after the model's start-up, where this runs.)
            name.startsWith("to-nostr") -> { m.life = 2; m.screen = Screen.Home }
            name.startsWith("pair") -> {
                m.screen = Screen.Pair
                if (name == "pair-autofill") { m.paired = true; m.pairDone = true; m.autofillAsk = true }
                else if (name == "pair-code") { m.pairStep = "Asking the KEY to pair with this app"; m.pairCode = "465 988" }
                else { m.found.add(FoundKey(null, "Favilla KEY 9EF1", -52)); m.found.add(FoundKey(null, "Favilla KEY 27C0", -84)) }
            }
            name.startsWith("vault") -> {
                m.screen = Screen.Vault
                if (name.startsWith("vault-old")) {
                    m.entries = accountsOld
                    if (name == "vault-old-login") m.open = Accounts.page(accountsOld).logins.first { it.site == "mail.example.com" }
                    if (name == "vault-old-only") m.open = Accounts.page(accountsOld).logins.first { it.site == "forum.example.net (old)" }
                }
                if (name == "vault-sheet") m.open = Accounts.page(accounts).logins.first { it.site == "cloud.example.io" }
                // A login's page (firmware issue #167): something to fix, nothing to fix, and the pages under it.
                if (name == "vault-sheet-ok") m.open = Accounts.page(accounts).logins.firstOrNull { val h = it.login?.health; h != null && h.hasCode && !io.favillakey.protocol.KeyMenu.Login.passwordState(h.breached, h.reused, h.strength).second } ?: Accounts.page(accounts).logins.first()
                if (name == "vault-sheet-fix") m.open = Accounts.page(accounts).logins.firstOrNull { val h = it.login?.health; h != null && !h.hasCode && io.favillakey.protocol.KeyMenu.Login.passwordState(h.breached, h.reused, h.strength).second } ?: Accounts.page(accounts).logins.first()
                if (name == "vault-change-site") { m.open = Accounts.page(accounts).logins.first(); m.loginSub = "change" }
                if (name == "vault-add-code") { m.open = Accounts.page(accounts).logins.first(); m.loginSub = "code" }
                if (name == "vault-edit") { m.open = Accounts.page(accounts).logins.first(); m.loginSub = "edit" }
                if (name == "vault-tidy") m.dup = AppChannel.DupCount(4, 1, 0)
                if (name == "vault-add") m.adding = true
                if (name == "vault-websites") { m.open = Accounts.page(accounts).logins.first(); m.loginSub = "websites" }
                if (name == "vault-folder-locked") m.folderShown = true
                if (name == "vault-change" || name == "vault-change-key") { m.open = Accounts.page(accounts).logins.first { it.site == "cloud.example.io" }; m.changing = true }
                if (name == "vault-asking") m.asking = "Hold ENTER on the KEY to save example.com"
                m.vaultInfo = AppChannel.VaultInfo(0, ByteArray(32), 1797059400, 108, true, 0, "vault.favillakey.io")
                if (name == "vault-backup") m.backupShown = true
                // Bringing passwords over (firmware issue #177).
                if (name == "vault-empty") m.entries = emptyList()
                if (name == "vault-import") m.importStart = true
                if (name.startsWith("vault-import-")) {
                    val rows = listOf(
                        io.favillakey.protocol.VaultImport.Row("https://github.example/login", "GitHub", "you", "sample-password-1", "", "otpauth://totp/you?secret=JBSWY3DPEHPK3PXP"),
                        io.favillakey.protocol.VaultImport.Row("https://bank.example", "Bank", "you@example.com", "sample-password-2", "Joint account"),
                        io.favillakey.protocol.VaultImport.Row("https://mail.example.com", "Mail", "you@example.com", "sample-password-3"),
                        io.favillakey.protocol.VaultImport.Row("https://travel.example", "Travel", "you", "sample-password-4"),
                        io.favillakey.protocol.VaultImport.Row("https://old.example", "Old forum", "you", "p\u0007"),
                    )
                    m.importPlan = io.favillakey.protocol.VaultImport.plan(rows, "Old Manager", io.favillakey.protocol.VaultImport.OnKey(accounts))
                    m.importOther = 2
                    if (name == "vault-import-done") m.importPhase = ImportPhase.Finished(4, emptyList(), emptyList(), "")
                }
                if (name.startsWith("vault-link")) BrowserLinkSample.apply(m, name)
            }
            name.startsWith("nostr") -> m.screen = Screen.Nostr
            name.startsWith("btc") -> { BitcoinStore.loadDemo(name); m.screen = Screen.Bitcoin }
            name.startsWith("settings") -> {
                m.screen = Screen.Settings
                // The simpler Settings (firmware issue #180): a new owner, Your KEY, Troubleshooting.
                if (name == "settings-new") m.paired = false
                if (name == "settings-key") m.settingsSub = "key"
                if (name == "settings-help") m.settingsSub = "trouble"
                if (name == "settings-autofill") m.settingsSub = "autofill"
                if (name == "settings-signer" || name == "settings-link") m.settingsSub = "connection"
            }
        }
    }
}
