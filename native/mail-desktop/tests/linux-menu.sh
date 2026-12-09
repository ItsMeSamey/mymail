#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT
# Compile before replacing HOME so rustup retains its host toolchain.
installer="$tmp/install-linux-menu"
rustc --edition=2021 -C opt-level=s -C strip=symbols install-linux-menu.rs -o "$installer"
export HOME="$tmp/test home" XDG_DATA_HOME="$tmp/menu data"
app=app.smallthings.email
"$installer"
entry="$XDG_DATA_HOME/applications/$app.desktop"
cmp "$app.desktop" "$entry"
desktop-file-validate "$entry"
grep -Fqx "Icon=$app" "$entry"
for size in 16 20 24 32 40 48 64 128 256; do
    png="$XDG_DATA_HOME/icons/hicolor/${size}x${size}/apps/$app.png"
    test "$(identify -format '%m %w %h' "$png")" = "PNG $size $size"
    convert "$png" null:
done
# Check source PNG bytes as well as decoded dimensions.
python3 - "$XDG_DATA_HOME" <<'PYTHON'
from pathlib import Path
from struct import unpack_from
import sys
ico = Path("windows-resources/email.ico").read_bytes()
icons = Path(sys.argv[1], "icons/hicolor")
for n in range(unpack_from("<H", ico, 4)[0]):
    start = 6 + n * 16
    size = ico[start] or 256
    length, offset = unpack_from("<II", ico, start + 8)
    assert (icons / f"{size}x{size}/apps/app.smallthings.email.png").read_bytes() == ico[offset:offset+length]
PYTHON
(cd "$tmp" && XDG_DATA_HOME=relative "$installer")
diff -r "$tmp/menu data" "$HOME/.local/share"
test ! -e "$tmp/relative"
if (cd "$tmp" && HOME=relative-home XDG_DATA_HOME=relative-data "$installer") 2>"$tmp/data-error"; then
    exit 1
else
    test "$?" -eq 2
fi
grep -Fq 'Set XDG_DATA_HOME or HOME to an absolute directory.' "$tmp/data-error"
test ! -e "$tmp/relative-home"
test ! -e "$tmp/relative-data"
export HOME="$tmp/other home"
unset XDG_DATA_HOME
"$installer"
diff -r "$tmp/menu data" "$HOME/.local/share"

# Smoke-test a complete install, then replace the executable in place.
prefix="$tmp/"'Email $"Suite"`β\'
built="$tmp/built email"
export XDG_DATA_HOME="$tmp/empty data" XDG_DATA_DIRS="$prefix/share:/usr/share" MAIL_INSTALL_MARKER="$tmp/launched"
check_menu() {
    desktop-file-validate "$prefix/share/applications/$app.desktop"
    /usr/bin/python3 - "$app" <<'PY'
import os, sys, time
from pathlib import Path
import gi
gi.require_version("Gtk", "3.0")
from gi.repository import Gio, Gtk
share = Path(os.environ["XDG_DATA_DIRS"].split(":")[0])
entry = sys.argv[1] + ".desktop"
app = Gio.DesktopAppInfo.new(entry)
assert app and Path(app.get_filename()) == share / "applications" / entry
theme = Gtk.IconTheme.new()
theme.set_custom_theme("hicolor")
icon = theme.lookup_by_gicon(app.get_icon(), 48, 0)
assert Path(icon.get_filename()) == share / (
    f"icons/hicolor/48x48/apps/{sys.argv[1]}.png")
assert icon.load_icon().get_width() == 48
assert app.supports_uris() and "x-scheme-handler/mailto" in app.get_supported_types()
assert entry in {handler.get_id() for handler in Gio.AppInfo.get_all_for_type("x-scheme-handler/mailto")}
assert "Compose" in app.list_actions()
marker = Path(os.environ["MAIL_INSTALL_MARKER"] + ".args")
def expect(dispatch, args):
    marker.unlink(missing_ok=True)
    dispatch()
    deadline = time.monotonic() + 3
    while not marker.exists() and time.monotonic() < deadline:
        time.sleep(.02)
    assert marker.read_bytes().splitlines() == [s.encode() for s in args]
expect(lambda: app.launch([], None), [])
uri = "mailto:one+tag@example.invalid?subject=A%20%26%20B&cc=two@example.invalid"
expect(lambda: app.launch_uris([uri], None), [uri])
expect(lambda: app.launch_action("Compose", None), ["--compose"])
PY
    test "$(cat "$MAIL_INSTALL_MARKER")" = "$1: $prefix/bin/email"
}
for version in first updated; do
    cat > "$built" <<EOF
#!/bin/sh
printf '%s\n' "$version: \$0" > "\$MAIL_INSTALL_MARKER"
for arg do printf '%s\n' "\$arg"; done > "\$MAIL_INSTALL_MARKER.args.tmp"
mv "\$MAIL_INSTALL_MARKER.args.tmp" "\$MAIL_INSTALL_MARKER.args"
EOF
    chmod +x "$built"
    HOME=relative-home XDG_DATA_HOME=relative-data "$installer" --prefix "$prefix" --binary "$built"
    cmp "$built" "$prefix/bin/email"
    "$prefix/bin/email"
    test "$(cat "$MAIL_INSTALL_MARKER")" = "$version: $prefix/bin/email"
    rm "$MAIL_INSTALL_MARKER"
    check_menu "$version"
done
# Resolve '..' after non-directory components just like the previous installer.
"$installer" --prefix "$built/child/../../canonical" --binary "$built"
cmp "$built" "$tmp/canonical/bin/email"
for bad in 'percent%' 'equal='; do
    if "$installer" --prefix "$tmp/$bad" --binary "$built" 2>/dev/null; then exit 1; fi
    test ! -e "$tmp/$bad"
done
chmod -x "$built"
if "$installer" --prefix "$prefix" --binary "$built" 2>/dev/null; then
    exit 1
fi
test -x "$prefix/bin/email"
cmp "$built" "$prefix/bin/email"

# After moving the installation, the installed executable can serve as its own source.
moved="$tmp/moved suite"
mv "$prefix" "$moved"
rm "$built" "$MAIL_INSTALL_MARKER"
test ! -e "$prefix"
prefix="$moved"
export XDG_DATA_DIRS="$prefix/share:/usr/share"
"$installer" --prefix "$prefix" --binary "$prefix/bin/email"
check_menu updated

sh tests/linux-menu-cache.sh "$installer"
sh tests/linux-menu-handlers.sh "$installer"
