#!/usr/bin/env python3
"""The KEY's menu icons as Android vector drawables (firmware issue #164, section 3).

The sources are the firmware repo's docs/brand/menu/*.svg (branch bitcoin-menus):
one stroked path each, 24 px box, stroke 1.8, round caps and joins. Each becomes
res/drawable/menu_<name>.xml with the same path and stroke, drawn in white for the
app to tint. Most are Lucide's (ISC licence, app/src/main/assets/lucide-LICENSE.txt).

The small ones the pages also need (list, lock, the chevrons...) are Lucide's too,
their paths written out below.

bitcoin, receive, key, keyshield and keyring are drawables the app already has.

Run:  pip install svgelements
      python3 scripts/make_menu_icons.py <the firmware repo's docs/brand/menu>
"""
import os, re, sys
from svgelements import Path

FROM_KEY = ["sign", "wallets", "verify", "scan", "setup", "eye", "qr", "cosigners", "forget", "usb", "book", "trash", "info"]
# 27 Dec 2026 (firmware issue #168): the VAULT menus and Phones. lock, gear and passkey replace the stand-ins of #165.
FROM_KEY += ["phone", "passkey", "password", "code", "backup", "gear", "bluetooth", "browser", "user", "limit", "lock"]
MORE = {
    "list": "M8 6h13M8 12h13M8 18h13M3 6h.01M3 12h.01M3 18h.01",
    "refresh": "M21 12a9 9 0 1 1-9-9c2.52 0 4.93 1 6.74 2.74L21 8M21 3v5h-5",
    "server": "M4 2h16a2 2 0 0 1 2 2v4a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2zM4 14h16a2 2 0 0 1 2 2v4a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2v-4a2 2 0 0 1 2-2zM6 6h.01M6 18h.01",
    "activity": "M22 12h-4l-3 9L9 3l-3 9H2",
    "dollar": "M12 2a10 10 0 1 0 0 20a10 10 0 1 0 0-20zM16 8h-6a2 2 0 1 0 0 4h4a2 2 0 1 1 0 4H8M12 18V6",
    "download": "M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4M7 10l5 5 5-5M12 15V3",
    "copy": "M10 8h10a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H10a2 2 0 0 1-2-2V10a2 2 0 0 1 2-2zM4 16c-1.1 0-2-.9-2-2V4c0-1.1.9-2 2-2h10c1.1 0 2 .9 2 2",
    "sliders": "M21 5h-7M10 5H3M21 12h-9M8 12H3M21 19h-5M12 19H3M14 3v4M8 10v4M16 17v4",
    "bolt": "M13 2L3 14h9l-1 8 10-12h-9l1-8z",
    "clock": "M12 2a10 10 0 1 0 0 20a10 10 0 1 0 0-20zM12 6v6l4 2",
    "search": "M11 3a8 8 0 1 0 0 16a8 8 0 1 0 0-16zM21 21l-4.3-4.3",
    "shield": "M20 13c0 5-3.5 7.5-7.66 8.95a1 1 0 0 1-.67-.01C7.5 20.5 4 18 4 13V6a1 1 0 0 1 1-1c2 0 4.5-1.2 6.24-2.72a1.17 1.17 0 0 1 1.52 0C14.51 3.81 17 5 19 5a1 1 0 0 1 1 1z",
    "checkcircle": "M12 2a10 10 0 1 0 0 20a10 10 0 1 0 0-20zM9 12l2 2 4-4",
    "monitor": "M4 3h16a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2zM8 21h8M12 17v4",
    "right": "M9 18l6-6-6-6",
    "left": "M15 18l-6-6 6-6",
    "down": "M6 9l6 6 6-6",
    "up": "M18 15l-6-6-6 6",
    # 30 Dec 2026 (firmware issue #180): the Settings page.
    "out": "M7 7h10v10M7 17L17 7",
    "wifi": "M12 20h.01M2 8.82a15 15 0 0 1 20 0M5 12.859a10 10 0 0 1 14 0M8.5 16.429a5 5 0 0 1 7 0",
    "wrench": "M14.7 6.3a1 1 0 0 0 0 1.4l1.6 1.6a1 1 0 0 0 1.4 0l3.77-3.77a6 6 0 0 1-7.94 7.94l-6.91 6.91a2.12 2.12 0 0 1-3-3l6.91-6.91a6 6 0 0 1 7.94-7.94l-3.76 3.76z",
    "privacy": "M8 11l2 2 4-4M11 3a8 8 0 1 0 0 16a8 8 0 1 0 0-16zM21 21l-4.3-4.3",
    "grid": "M4 3h5a1 1 0 0 1 1 1v5a1 1 0 0 1-1 1H4a1 1 0 0 1-1-1V4a1 1 0 0 1 1-1zM15 3h5a1 1 0 0 1 1 1v5a1 1 0 0 1-1 1h-5a1 1 0 0 1-1-1V4a1 1 0 0 1 1-1zM15 14h5a1 1 0 0 1 1 1v5a1 1 0 0 1-1 1h-5a1 1 0 0 1-1-1v-5a1 1 0 0 1 1-1zM4 14h5a1 1 0 0 1 1 1v5a1 1 0 0 1-1 1H4a1 1 0 0 1-1-1v-5a1 1 0 0 1 1-1z",
    "alert": "M10.29 3.86L1.82 18a2 2 0 0 0 1.71 3h16.94a2 2 0 0 0 1.71-3L13.71 3.86a2 2 0 0 0-3.42 0zM12 9v4M12 17h.01",
}
OUT = os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "res", "drawable")

def drawable(d):
    # Absolute commands with plain separators: nothing for the phone's path reader to trip on.
    norm = Path(d).d(relative=False)
    return ('<vector xmlns:android="http://schemas.android.com/apk/res/android" android:width="24dp" android:height="24dp" '
            'android:viewportWidth="24" android:viewportHeight="24">\n'
            f'    <path android:pathData="{norm}" android:strokeColor="#FFFFFFFF" android:strokeWidth="1.8" '
            'android:strokeLineCap="round" android:strokeLineJoin="round" android:fillColor="#00000000"/>\n</vector>\n')

def one_path(file):
    """The icon as one path. The first icons are one <path>; the VAULT ones (27 Dec 2026) are Lucide's own
    files, several paths, rects, circles and lines in a group: each becomes a subpath."""
    svg = open(file).read()
    if svg.count("<path") == 1 and not re.search(r"<(rect|circle|line|ellipse|polyline|polygon)\b", svg):
        return re.search(r'<path d="([^"]+)"', svg).group(1)
    from svgelements import SVG, Shape
    return " ".join(Path(e).d(relative=False) for e in SVG.parse(file).elements() if isinstance(e, Shape))

def main(src):
    paths = dict(MORE)
    for n in FROM_KEY:
        paths[n] = one_path(os.path.join(src, n + ".svg"))
    for n, d in sorted(paths.items()):
        with open(os.path.join(OUT, f"menu_{n}.xml"), "w") as f: f.write(drawable(d))
        print("menu_" + n)

if __name__ == "__main__":
    main(sys.argv[1])
