#!/bin/bash
# The sealed folder across an activity stop and start (firmware issue #166): the file picker is another
# activity, so ours stops while it is in front. Run by scripts/shots.sh on the emulator, debug build, no KEY
# (FolderTest.kt gives the answers a KEY would). Each step's line is printed; the run fails if one is wrong.
set -u
PKG=io.favillakey.app
bad=0
step() {   # step <name> <what the line must hold>
  adb logcat -c
  adb shell am start -W -n $PKG/.MainActivity --es foldertest "$1" >/dev/null
  sleep 4
  line=$(adb logcat -d -s Favilla:I | grep "FVTEST $1 " | tail -1 | sed 's/.*FVTEST/FVTEST/')
  echo "FOLDER-TEST $line"
  case "$line" in *"$2"*) ;; *) echo "FOLDER-TEST FAILED: wanted $2"; bad=1;; esac
}
leave() { adb shell input keyevent KEYCODE_HOME; sleep 3; }

adb shell am force-stop $PKG
step make "phase=OPEN items=0"
# As ADD FILES: the folder is held, our activity stops behind the picker, the pick comes back.
step hold "phase=OPEN"
leave
step add "phase=OPEN items=1 waiting=0 left=0"
# Any other way of leaving locks it. A file arriving now is sealed to the folder's public key.
leave
step add "phase=LOCKED items=0 waiting=1 left=0 refused=false"
step open "phase=OPEN items=2 waiting=0"
# Several files shared in while it is locked.
leave
step add2 "phase=LOCKED items=0 waiting=2 left=0"
step open "phase=OPEN items=4 waiting=0"
adb shell am force-stop $PKG
[ $bad = 0 ] && echo "FOLDER-TEST PASSED" || echo "FOLDER-TEST FAILED"
exit $bad
