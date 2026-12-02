#!/bin/bash
# The Nostr client is the KEY's own PWA with the iPhone app's bridge. Both are
# taken from the iPhone app's repo (its copies are kept in step with the
# firmware by its own sync job), so the two apps always run the same client.
# CI runs this before every build; the files are not checked in here.
set -e
cd "$(dirname "$0")/.."
OUT=app/src/main/assets/nostr
BASE=https://raw.githubusercontent.com/Favilla-Pty-Ltd/favilla-ios/main/Nostr
mkdir -p "$OUT"
for f in pwa.html bridge.js PWA_SOURCE.txt; do
  curl -fsSL --retry 3 "$BASE/$f" -o "$OUT/$f.new"
  mv "$OUT/$f.new" "$OUT/$f"
done
grep -q 'data-pwa-build=' "$OUT/pwa.html"
grep -q '__favillaBridge' "$OUT/bridge.js"
echo "Nostr client: $(grep 'pwa build' "$OUT/PWA_SOURCE.txt"), $(wc -c < "$OUT/pwa.html") bytes"
