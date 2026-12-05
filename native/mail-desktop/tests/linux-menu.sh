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

# Smoke-test a complete install, then replace the executable in place.
prefix="$tmp/"'Email $Suite'
built="$tmp/built email"
export XDG_DATA_HOME="$tmp/empty data" XDG_DATA_DIRS="$prefix/share:/usr/share" MAIL_INSTALL_MARKER="$tmp/launched"
for version in first updated; do
    printf '#!/bin/sh\nprintf "%%s\\n" "%s" > "$MAIL_INSTALL_MARKER"\n' "$version" > "$built"
    chmod +x "$built"
    python3 install-linux-menu.py --prefix "$prefix" --binary "$built"
    cmp "$built" "$prefix/bin/email"
    "$prefix/bin/email"
    test "$(cat "$MAIL_INSTALL_MARKER")" = "$version"
    rm "$MAIL_INSTALL_MARKER"
    desktop-file-validate "$prefix/share/applications/$app.desktop"
    /usr/bin/python3 - "$app" <<'PY'
import os, sys, time
from pathlib import Path
import gi
gi.require_version("Gtk", "3.0")
from gi.repository import Gio, Gtk
app = Gio.DesktopAppInfo.new(sys.argv[1] + ".desktop")
theme = Gtk.IconTheme.new()
theme.set_custom_theme("hicolor")
icon = theme.lookup_by_gicon(app.get_icon(), 48, 0)
assert Path(icon.get_filename()) == Path(os.environ["XDG_DATA_DIRS"].split(":")[0]) / (
    f"icons/hicolor/48x48/apps/{sys.argv[1]}.png")
assert icon.load_icon().get_width() == 48
assert app.launch([], None)
for _ in range(100):
    if Path(os.environ["MAIL_INSTALL_MARKER"]).exists() and Path(os.environ["MAIL_INSTALL_MARKER"]).stat().st_size:
        break
    time.sleep(.02)
PY
    test "$(cat "$MAIL_INSTALL_MARKER")" = "$version"
done
chmod -x "$built"
if python3 install-linux-menu.py --prefix "$prefix" --binary "$built" 2>/dev/null; then
    exit 1
fi
test -x "$prefix/bin/email"
cmp "$built" "$prefix/bin/email"
