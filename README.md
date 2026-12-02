# Favilla for Android

The Android twin of the Favilla iPhone app: passwords, passkeys and one-time codes kept on a Favilla KEY and used with a press on it. The phone keeps no passwords.

- `protocol/`: the KEY's protocol in plain Kotlin, with tests against the firmware's vectors. `./gradlew :protocol:test`
- `app/`: the app (Kotlin, Jetpack Compose, Android 14 and later).
- `PARITY.md`: what the iPhone and Android apps each have.
- `CLAUDE.md`: how the work is done and the rulings that shape the app.

Fonts: Archivo, SIL Open Font License (`app/src/main/assets/Archivo-OFL.txt`).
