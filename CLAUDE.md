# favilla-android: notes for Claude sessions

## Working with the firmware chat (read first)
- The KEY firmware is done in a separate chat. Never change `Favilla-Pty-Ltd/favilla-key-firmware` from here, apart from issue comments.
- The interface is `docs/BLE_PASSKEY_PROTOCOL.md` in that repo. Build the app against it. Only the firmware chat edits it.
- The chats coordinate through the firmware repo's Issues. Rules are in issue #1. At the start of every session, and before saying you're done, list the open issues:
  ```
  gh api "repos/Favilla-Pty-Ltd/favilla-key-firmware/issues?state=open" -q '.[] | "#\(.number) [\(.labels|map(.name)|join(","))] \(.title)"'
  ```
  `gh issue` doesn't work from Claude sessions; use `gh api`.
- Work the issues labelled `for-app` in both apps (see "The twin app"). Comment as you go with both build numbers, and close them when done (or relabel `bench` if the owner has to test first).
- When the app needs something from the KEY, open an issue labelled `for-firmware` (plus `protocol` if it changes bytes) with the exact characteristic, bytes and behaviour.
- `needs-josh` means wait for the owner. Never put secrets, passwords or personal bench logs in an issue or a file. No people's names in repo files.

## The twin app
- This is the Android twin of the iPhone app, `Favilla-Pty-Ltd/favilla-ios`. Its CLAUDE.md holds the rulings; they apply here unless this file says otherwise.
- A change to behaviour, wording, a screen or the protocol in one app is made in the other in the same piece of work, where it applies. If it does not apply, or is left for later, say so in `PARITY.md` in both repos.
- The protocol tests use the same vectors in both apps (`protocol/src/test` here, `Tests/main.swift` there). A new vector goes into both.
- `PARITY.md` lists every feature and which app has it. Update it with every feature.
- File by file: `protocol/.../AppChannel.kt` = `Shared/AppChannel.swift`; `Cbor.kt` = `Shared/CBOR.swift`; `Ctap.kt` = `Shared/Ctap.swift`; `KeyChannel.kt` + `app/.../BleLink.kt` = `Shared/KeySession.swift`; `Sites.kt` = family and host in `Shared/NewPassword.swift`; `Accounts.kt` and `Screens.kt` = `App/AccountsView.swift`; `Brand.kt` = `Shared/Brand.swift`; `MainActivity.kt` = `App/AppShape.swift`; `NostrClient.kt` = `App/NostrClientView.swift`; `NostrLink.kt` + `protocol/.../ApiWire.kt` = `App/KeyApi.swift` and `App/NostrLink.swift`; `provider/` = `AutoFill/` with `Shared/SignInView.swift` and `Shared/SaveToKey.swift`; `Demo.kt` = Demo in `Shared/KeyLink.swift`.

## Build and ship
- Two modules. `:protocol` is plain Kotlin with no Android in it (bytes, MACs, pairing, CBOR, CTAP2, the session, the Accounts grouping): everything that can be tested without a phone lives there. `:app` is the Android app (Kotlin, Jetpack Compose, minimum Android 14 for Credential Manager providers).
- CI (`.github/workflows/android.yml`) on every push: `:protocol:test`, a debug APK (artifact `favilla-android-apk`, named with the run number), then the emulator in sample mode with screenshots printed into the log.
- The build number is the run number. Bump `versionName` in `app/build.gradle.kts` only for user-visible releases.
- Claude sessions have no Android SDK and cannot reach Maven, so only CI compiles `:app`. The `:protocol` sources and tests can be compiled and run in a session with the Kotlin compiler and JUnit that Gradle ships in `/opt/gradle/lib` (compile `protocol/src` with `kotlin-compiler-embeddable`, run with `org.junit.runner.JUnitCore`).
- Debug builds are signed with one key kept in the Actions cache (`favilla-debug-keystore-2`, made by the workflow the first time), so a new build installs over the last and the phone keeps its pairing. If that cache is lost, the old app has to be uninstalled once. A release key is not set up yet (the owner's decision).
- `scripts/sync_nostr.sh` fetches the Nostr client (the page and the bridge) from the iPhone app's repo; CI puts them in the APK's assets. Not checked in.
- `scripts/sync_privileged.sh` fetches the published list of browsers allowed to speak for a web page; CI puts it in the APK's assets. It is not checked in.

## Seeing the UI
- Sample runs, debug builds only, no KEY: `adb shell am start -n io.favillakey.app/.MainActivity --es demo <name>`. Names are in `Demo.kt` (`nostr` loads the real client with no KEY, `home-vault`, `pair`, `pair-code`, `vault`, `vault-sheet`, `vault-tidy`, `vault-add`, `settings`...) and `x-...` for the sign-in sheets (`provider/SheetActivity.kt`).
- CI prints each as a small JPEG between SHOT-BEGIN and SHOT-END in the build log (`scripts/shots.sh`), dark and light. Look at the screenshots before shipping a layout change.

## Rulings that shape the app
- Everything the iPhone app's CLAUDE.md rules about the KEY applies: the KEY sends the login and the app hands it over and keeps nothing; passkeys are CTAP2 and a registration is handed to the phone with a "none" attestation; one login is a site family and a username; one account, one row; a new password is saved when it is filled.
- A paired app sends CTAP2 through the app channel (`0x35`), as the iPhone app does; the raw FIDO framing on 8F1A0010-12 is written and tested in `Ctap.kt` but not wired to Bluetooth, since the KEY refuses the raw paths once an app is paired.
- Trust: a KEY is this phone's KEY only once an answer from it has passed the app channel's MAC (the pairing run ends with one). A paired phone connects only to that address. Only a pairing run the owner starts may make the phone's Bluetooth bond. An unauthenticated "not paired" clears nothing: the page offers PAIR AGAIN and "Forget the app's pairing", and only the owner's tap forgets.
- A pairing run has the KEY to itself (`Store.pairingActive`).
- The pairing (channel key and client id) is sealed by an Android Keystore key and never backed up or transferred. The counter is written before it is used. The app and its credential service are one process, so one counter serves both.
- Credential Manager: the service (`provider/FavillaCredentialService.kt`) only offers one entry per kind and never talks to the KEY or lists accounts; the sheet does the work once the owner picks Favilla. A browser's origin is trusted only if the browser is on the published list; an app's passkey request is signed with the origin `android:apk-key-hash:...` for the site's server to check.
- Password boxes in apps and browsers that use Android's Autofill framework (most of them: Credential Manager only serves apps that ask through it) are served by `provider/FavillaAutofillService.kt` (10 Dec 2026, the owner: "the same way it does on iphone"). Like the credential service it only offers one row, "Favilla KEY", and asks the KEY nothing; the row opens the sheet, and the login goes from the sheet into the two boxes. A page's address is taken only from a browser on the published list, checked by its signing certificate (any app can claim any address to Autofill); any other app is asked about by its package name. It never asks Autofill to save. The owner chooses Favilla KEY as the phone's service (Settings in the app has the button), and in Chrome turns on "Autofill using another service". Not run on a phone yet.
- Clipboard copies are marked sensitive and cleared after 2 minutes.
- Nostr client (2 Dec 2026): as on iPhone, the KEY's own PWA, unchanged, in a web view (`NostrClient.kt`), with the iPhone app's `bridge.js`. Both files are taken from `favilla-ios` (`Nostr/pwa.html`, `Nostr/bridge.js`) by `scripts/sync_nostr.sh` when CI builds, so the two apps run the same client; they are never checked in here (the page must not be copied into another repo, firmware issue #71). Do not patch either file here: a page patch goes in the iPhone repo's `bridge.js`.
- The bridge expects `window.webkit.messageHandlers`; `SHIM` in `NostrClient.kt` provides it over a web message listener, and the word "iPhone" in the bridge is replaced with "phone" as it is loaded. Scripts go in at document start (androidx.webkit), the route first, then the shim, then the bridge. The page is served at `https://appassets.androidplatform.net/` from the APK and nothing else is served there.
- Two routes (`NostrLink.kt`, Settings > Nostr client): Bluetooth = one API request (`0x3A`, answer `0xB8`) per call on the paired app channel, the KEY in its NOSTR Bluetooth mode; Wi-Fi = plain HTTP to the KEY on the local network, local addresses only (`ApiWire.isLocal`). One link to the KEY at a time for the whole app (`KeyClient.one`): the client's link steps aside for a VAULT session or a pairing run and dials again on its next call.
- Not built on Android yet: Sign for other apps (the bunker), calls, link previews, the hand-over page, the sealed folder's pages (its bytes and sealing are in `protocol/.../SealedFolder.kt` = `Shared/SealedFolder.swift`, same vectors), the quantum-safe vault's pages (its public lock is read and proved in `protocol/.../Vault.kt` = `BitcoinCore/.../Vault.swift`, same vector, `VaultTest`; V2, the lock with tags, firmware issue #122, is read too, against `protocol/src/test/resources/pqsb_tags.json`, the same file as the iPhone app's, the iPhone app takes V2 from a KEY since 8 Dec 2026 on the owner's word; here nothing imports a vault yet, and when it does it passes `keyLevels + keyLevelsV2`). See `PARITY.md`. BITCOIN later, as on iPhone.
- Brand: Archivo, brass #C9A45C, ink #F4F2EE, the Entropy Ember and the FAVILLA KEY wordmark (`Brand.kt`), the same palette and type scale as `Shared/Brand.swift`. Mode icons are made from the firmware repo's `docs/brand/mode-*.svg`; do not edit the drawables by hand.
- The owner's instructions: every step names the app or site and device first, written out in full, commands in separate code blocks, no em dashes.

## Not run on a phone yet
- Written 2 Dec 2026 before the test phone (Android 16) arrived. `BleLink.kt`, `KeyClient.kt`, `Store.kt` and `provider/` have only been compiled; remove this section's items as the bench proves them: scan and connect, the phone's Bluetooth pairing prompt, MTU and write pacing, the pairing code, TIME and HELLO, LIST, FILL into an app and into Chrome, passkey sign-in and creation in Chrome and in an app, password save, Find my KEY, delete, tidy, the Nostr client over Bluetooth and over Wi-Fi (CI only proves the page loads and the bridge runs).
