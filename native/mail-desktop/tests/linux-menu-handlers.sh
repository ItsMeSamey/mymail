#!/bin/sh
# Registration and recovery in a synthetic XDG tree. Don't launch either handler.
set -eu
installer=${1:?expected absolute installer path}
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT
export HOME="$tmp/home" XDG_DATA_HOME="$tmp/data" XDG_DATA_DIRS="$tmp/empty"
export XDG_CONFIG_HOME="$tmp/config" XDG_CONFIG_DIRS="$tmp/empty"
apps="$XDG_DATA_HOME/applications"
mkdir -p "$apps" "$HOME" "$XDG_CONFIG_HOME" "$XDG_DATA_DIRS" "$tmp/bin"
ln -s /bin/true "$tmp/bin/email" # satisfy GIO executable lookup
export PATH="$tmp/bin:$PATH"
cat >"$apps/other.desktop" <<'EOF'
[Desktop Entry]
Type=Application
Name=Other Mail
Exec=/bin/true %u
MimeType=x-scheme-handler/mailto;
EOF
printf '[Default Applications]\nx-scheme-handler/mailto=other.desktop;\n' >"$tmp/defaults"
cp "$tmp/defaults" "$XDG_CONFIG_HOME/mimeapps.list"
update-desktop-database "$apps"
check_handlers() {
    /usr/bin/python3 - "$1" <<'PY'
import sys
from gi.repository import Gio
kind = "x-scheme-handler/mailto"
mail = "app.smallthings.email.desktop"
ids = [app.get_id() for app in Gio.AppInfo.get_all_for_type(kind)]
assert ids.count(mail) == int(sys.argv[1]) and "other.desktop" in ids, ids
assert Gio.AppInfo.get_default_for_type(kind, True).get_id() == "other.desktop"
PY
    cmp "$tmp/defaults" "$XDG_CONFIG_HOME/mimeapps.list"
}
check_handlers 0
for failure in missing unsuccessful; do
    if [ "$failure" = unsuccessful ]; then ln -s /bin/false "$tmp/bin/update-desktop-database"; fi
    if PATH="$tmp/bin" "$installer" 2>"$tmp/error"; then exit 1; else test "$?" -eq 1; fi
    grep -Fq 'launcher copied but update-desktop-database failed' "$tmp/error"
    test -s "$apps/app.smallthings.email.desktop"
    check_handlers 0
done
rm "$tmp/bin/update-desktop-database"
"$installer"
check_handlers 1
"$installer"
check_handlers 1
