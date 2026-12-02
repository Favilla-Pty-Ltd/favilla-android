#!/bin/bash
# The published list of browsers allowed to ask for a site's passkey on behalf of
# a web page (Google's list for credential providers). The app reads it from its
# assets to check a browser before trusting the origin it names.
# CI runs this before every build; the file is not checked in.
set -e
cd "$(dirname "$0")/.."
OUT=app/src/main/assets/privileged-apps.json
curl -fsSL --retry 3 https://www.gstatic.com/gpm-passkeys-privileged-apps/apps.json -o "$OUT.new"
python3 -c "import json,sys; d=json.load(open('$OUT.new')); n=len(d['apps']); print('privileged browsers:', n); sys.exit(0 if n>0 else 1)"
mv "$OUT.new" "$OUT"
