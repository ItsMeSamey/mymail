#!/bin/sh
# One absolute installer path; never launch the installed app.
set -eu
installer=${1:?expected installer executable}
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT
export HOME="$tmp/home" XDG_DATA_HOME="$tmp/data" XDG_DATA_DIRS=/usr/share
theme=$XDG_DATA_HOME/icons/hicolor
for size in 16 20 24 32 40 48 64 128 256; do
    mkdir -p "$theme/${size}x${size}/apps"
done
cp /usr/share/icons/hicolor/index.theme "$theme/index.theme"
other=unrelated-cache-fixture
app=app.smallthings.email
convert -size 48x48 xc:blue "$theme/48x48/apps/$other.png"
gtk-update-icon-cache --quiet "$theme"
test -s "$theme/icon-theme.cache"

# A fresh GTK reader must resolve both icons from this theme, not a fallback.
lookup() {
    /usr/bin/python3 - "$theme" "$@" <<'PY'
from pathlib import Path
import sys, gi
gi.require_version("Gtk", "3.0")
from gi.repository import Gtk
root = Path(sys.argv[1])
theme = Gtk.IconTheme.new()
theme.set_search_path([str(root.parent)])
theme.set_custom_theme("hicolor")
for name in sys.argv[2:]:
    icon = theme.lookup_icon(name, 48, 0)
    if not icon or Path(icon.get_filename()) != root / f"48x48/apps/{name}.png":
        sys.exit(f"GTK did not resolve {name} from the fixture")
    assert icon.load_icon().get_width() == 48
PY
}
lookup "$other"
"$installer"
lookup "$other" "$app"
test -s "$theme/icon-theme.cache"

# Exercise updater failures without using anything in the user's PATH or profile.
tools="$tmp/updaters"
mkdir "$tools"
ln -s "$(command -v update-desktop-database)" "$tools/update-desktop-database"
export XDG_DATA_HOME="$tmp/uncached"
theme="$XDG_DATA_HOME/icons/hicolor"
entry="$XDG_DATA_HOME/applications/$app.desktop"
PATH="$tools" "$installer"
test ! -e "$theme/icon-theme.cache"

# Identical PNG files do not prove that a preexisting index contains our icon.
# A failed first install must not publish the launcher; an update keeps the old one.
mv "$entry" "$tmp/installed-entry"
gtk-update-icon-cache --force --ignore-theme-index --quiet "$theme"
cache_failure() {
    if PATH="$tools" "$installer" 2>"$tmp/error"; then
        echo "unexpected success with unavailable cache updater" >&2
        exit 1
    else
        test "$?" -eq 1
    fi
    grep -Fq "$1" "$tmp/error"
}
cache_failure 'existing icon cache needs updating'
test ! -e "$entry"
printf 'previous launcher\n' > "$entry"
ln -s /bin/false "$tools/gtk-update-icon-cache"
ln -s "$(command -v gtk-update-icon-cache)" "$tools/gtk4-update-icon-cache"
cache_failure 'gtk-update-icon-cache failed'
test "$(cat "$entry")" = 'previous launcher'
# Only an absent first updater should fall back to the GTK4 command name.
rm "$tools/gtk-update-icon-cache"
PATH="$tools" "$installer"
cmp "$entry" "$tmp/installed-entry"
