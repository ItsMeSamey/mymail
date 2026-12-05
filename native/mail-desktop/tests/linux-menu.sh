#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT
export HOME="$tmp/test home" XDG_DATA_HOME="$tmp/menu data"
app=app.smallthings.email
python3 install-linux-menu.py
entry="$XDG_DATA_HOME/applications/$app.desktop"
desktop-file-validate "$entry"
grep -Fqx "Icon=$app" "$entry"
for size in 16 20 24 32 40 48 64 128 256; do
    png="$XDG_DATA_HOME/icons/hicolor/${size}x${size}/apps/$app.png"
    test "$(identify -format '%m %w %h' "$png")" = "PNG $size $size"
    convert "$png" null:
done
unset XDG_DATA_HOME
python3 install-linux-menu.py
diff -r "$tmp/menu data" "$HOME/.local/share"
