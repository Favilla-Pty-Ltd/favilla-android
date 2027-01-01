#!/bin/bash
# Screenshots of the sample runs on the emulator, printed into the build log as
# small JPEGs between SHOT-BEGIN and SHOT-END (the artifact store isn't reachable
# from every reader), and kept in shots/ for the artifact.
# Run by .github/workflows/android.yml inside the emulator step.
set -u
APK=app/build/outputs/apk/debug/app-debug.apk
PKG=io.favillakey.app
mkdir -p shots
adb install -r "$APK"
adb shell settings put global window_animation_scale 0
adb shell settings put global transition_animation_scale 0
adb shell settings put global animator_duration_scale 0
adb shell settings put global hide_error_dialogs 1

shoot() {   # shoot <file name> <sample run>
  adb shell am force-stop $PKG
  adb shell am start -W -n $PKG/.MainActivity --es demo "$2" >/dev/null
  sleep 4
  # The emulator's own "isn't responding" box (the launcher, on a slow machine) must not cover the page.
  adb shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS >/dev/null 2>&1; sleep 1
  adb exec-out screencap -p > "shots/$1.png"
}

adb shell cmd uimode night yes
for m in unpaired vault-old vault-old-login vault-old-only signin-ask signin-key signin-done signin-scanned signin-waiting signin-silent signin-failed settings-signer x-signer-new x-signer-key x-signer-sign x-signer-failed x-bunker x-bunker-open x-bunker-failed settings-link signin-relay signin-relay-link signin-link-copied home-vault home-nostr pair pair-code settings settings-new settings-key settings-help settings-autofill to-nostr-wifi pair-autofill vault-autofill-off vault-empty vault-import vault-import-plan vault-import-done vault vault-tidy vault-sheet vault-sheet-fix vault-sheet-ok vault-change-site vault-add-code vault-edit vault-add vault-change vault-change-key vault-plus vault-websites vault-folder-locked vault-asking vault-backup vault-link vault-link-pair vault-link-warn vault-link-filled vault-link-pages vault-link-pages-wait vault-link-browsers btc-home btc-add btc-add-more btc-scan-private btc-scan-xpub btc-info btc-multisig-1 btc-multisig btc-multisig-add btc-multisig-test btc-multisig-keep btc-multisig-untested btc-receive btc-receive-check btc-send-review btc-send-review-details btc-send-sign btc-send-sign-info btc-wallet btc-wallet-info settings settings-end settings-nostr x-signin x-waiting x-code x-passkey x-create x-save x-save-change x-failed; do
  shoot "$m" "$m"
done
adb shell cmd uimode night no
for m in vault-old vault-old-login signin-ask signin-done settings-signer x-signer-new x-signer-sign settings settings-new settings-key settings-help settings-autofill to-nostr-wifi pair-autofill vault-autofill-off vault-empty vault-import vault-import-plan vault-import-done home-vault btc-home btc-add btc-scan-private btc-multisig btc-receive btc-send-review btc-send-sign btc-wallet pair vault vault-sheet x-waiting; do
  shoot "light-$m" "$m"
done
adb shell cmd uimode night yes

# The Nostr client itself: the real page in the web view, given time to start.
adb shell am force-stop $PKG
adb logcat -c
adb shell am start -W -n $PKG/.MainActivity --es demo nostr >/dev/null
sleep 25
adb exec-out screencap -p > shots/nostr.png
adb logcat -d | grep -i -E "chromium|FavillaClient" | grep -v -i "gpu\|vulkan\|egl" | tail -40 || true

# The sealed folder across an activity stop and start (firmware issue #166).
bash scripts/folder_test.sh; FOLDER=$?

# Anything the app logged or crashed with during the runs.
adb logcat -d -s AndroidRuntime:E | tail -60 || true

ls -la shots
for f in shots/*.png; do
  convert "$f" -resize 540x -quality 70 "${f%.png}.jpg"
  echo "SHOT-BEGIN $(basename "${f%.png}")"; base64 -w 0 "${f%.png}.jpg" | fold -w 2000; echo; echo "SHOT-END"
done
exit ${FOLDER:-0}
