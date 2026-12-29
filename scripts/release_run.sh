#!/bin/bash
# The release build, run for the first time anywhere (firmware issue #174): signed in this job with a
# throwaway key by the owner's own script, installed on the emulator, opened, and each door tapped.
# A release build has no sample runs, so the pages are those of a phone that is not paired:
# Home, VAULT (which asks to pair), NOSTR (the real client), BITCOIN and Settings.
# Each page's words are printed, with a screenshot, and the run fails if the app stops or a page is wrong.
# Run by .github/workflows/android.yml inside the emulator step, after scripts/shots.sh.
set -u
APK=throwaway/release-throwaway.apk
PKG=io.favillakey.app
bad=0
fail() { echo "RELEASE-RUN FAILED: $1"; bad=1; }

[ -f "$APK" ] || { echo "RELEASE-RUN FAILED: no signed release build to run"; exit 1; }
adb uninstall $PKG >/dev/null 2>&1          # the debug build is signed with another key
adb install "$APK" >/dev/null || { echo "RELEASE-RUN FAILED: the release build did not install"; exit 1; }
for p in BLUETOOTH_SCAN BLUETOOTH_CONNECT RECORD_AUDIO CAMERA POST_NOTIFICATIONS; do adb shell pm grant $PKG android.permission.$p >/dev/null 2>&1; done
adb shell cmd uimode night yes
adb logcat -c

dump() { adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb exec-out cat /sdcard/ui.xml > ui.xml 2>/dev/null; }
words() { python3 -c '
import re,sys
s=open("ui.xml",encoding="utf-8",errors="replace").read()
out=[]
for m in re.finditer(r"<node [^>]*>", s):
    n=m.group(0)
    for k in ("text","content-desc"):
        v=re.search(k+"=\"([^\"]*)\"", n)
        if v and v.group(1) and v.group(1) not in out: out.append(v.group(1))
print(" | ".join(out)[:600])'; }
tap() {   # tap <the words on the thing to tap>
  dump
  xy=$(python3 -c '
import re,sys
s=open("ui.xml",encoding="utf-8",errors="replace").read()
for m in re.finditer(r"<node [^>]*>", s):
    n=m.group(0)
    if ("text=\""+sys.argv[1]+"\"") in n or ("content-desc=\""+sys.argv[1]+"\"") in n:
        b=re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", n)
        if b:
            x1,y1,x2,y2=map(int,b.groups()); print((x1+x2)//2,(y1+y2)//2); break' "$1")
  [ -n "$xy" ] || { fail "nothing to tap that says $1"; return 1; }
  adb shell input tap $xy; sleep 3
}
page() {   # page <name> <words it must show> [words it must not show]
  dump
  adb exec-out screencap -p > "shots/release-$1.png"
  echo "RELEASE-RUN $1: $(words)"
  grep -q "$2" ui.xml || fail "$1 does not show: $2"
  if [ -n "${3:-}" ] && grep -q "$3" ui.xml; then fail "$1 shows: $3"; fi
  adb shell pidof $PKG >/dev/null || fail "the app is not running at $1"
}
home() { adb shell am force-stop $PKG; adb shell am start -W -n $PKG/.MainActivity >/dev/null; sleep 5; }

# Asked for a sample run: a release build must ignore it and open on Home.
adb shell am start -W -n $PKG/.MainActivity --es demo vault >/dev/null
sleep 6
adb shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS >/dev/null 2>&1; sleep 1
page home "Where to?" "Sample data"
grep -q "Not paired yet" ui.xml || fail "Home does not say the phone is not paired: a sample run may be on"

tap "VAULT" && page vault "KEY"
home
# The Nostr client is a web view: reading its words stops the phone's own screen reader tool (a fault of
# the tool, seen on run 116), so this page is a screenshot and a check that the app is still running. The
# native "can't start" page would have words; the client has none the tool can read.
tap "NOSTR" && { sleep 12; adb exec-out screencap -p > shots/release-nostr.png; adb shell pidof $PKG >/dev/null || fail "the app is not running at nostr"; echo "RELEASE-RUN nostr: (a screenshot)"; }
home
tap "BITCOIN" && page bitcoin "Bitcoin"
home
tap "Settings" && page settings "Done"
for i in 1 2 3 4 5 6; do adb shell input swipe 500 1800 500 300 200; sleep 1; done; sleep 1
page settings-end "beta" "Not run against"
grep -q "SIGN FOR OTHER APPS\|The bunker" ui.xml && fail "the release build offers Sign for other apps"

# What the release build wrote to the phone's log, and whether it stopped.
adb logcat -d > release-logcat.txt
# Only the app's own process counts: other things on the emulator stop too (its screen reader tool, its launcher).
if grep -A 2 "FATAL EXCEPTION" release-logcat.txt | grep -q "Process: $PKG"; then grep -B 1 -A 14 "Process: $PKG" release-logcat.txt | head -50; fail "the release build crashed"; fi
n=$(grep -c "Favilla\b" release-logcat.txt || true)
echo "RELEASE-RUN log: $(grep -c "FVTEST" release-logcat.txt || true) test lines (must be 0), $n lines naming Favilla"
grep -q "FVTEST" release-logcat.txt && fail "the folder test ran in a release build"
if adb shell dumpsys package $PKG | grep -q "DEBUGGABLE"; then fail "the installed release build is debuggable"; fi
adb shell dumpsys package $PKG | grep -m1 "versionName" | sed 's/^ */RELEASE-RUN /'

for f in shots/release-*.png; do
  n=$(basename "$f" .png)
  convert "$f" -resize 380x -quality 62 "shots/$n.jpg" 2>/dev/null && rm "$f"
  echo "SHOT-BEGIN $n"; base64 -w 76 "shots/$n.jpg"; echo "SHOT-END"
done
adb uninstall $PKG >/dev/null 2>&1
[ $bad = 0 ] && echo "RELEASE-RUN PASSED" || echo "RELEASE-RUN FAILED"
exit $bad
