#!/bin/sh
# Requires Xvfb, D-Bus and Python GI/AT-SPI.
set -eu
binary=$(realpath "${1:?usage: linux-service-settings.sh /path/to/email}")
here=$(CDPATH='' cd -- "$(dirname -- "$0")" && pwd)
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT
export MAIL_SERVICE_TEST_HOME="$tmp" HOME="$tmp" XDG_RUNTIME_DIR="$tmp/run" XDG_CONFIG_HOME="$tmp/config"
export XDG_DATA_HOME="$tmp/data" XDG_CACHE_HOME="$tmp/cache" XDG_STATE_HOME="$tmp/state"
mkdir -m 700 "$XDG_RUNTIME_DIR" "$tmp/bin"
ln -s "$here/fixtures/test-systemctl" "$tmp/bin/systemctl"
unset DBUS_SESSION_BUS_ADDRESS AT_SPI_BUS_ADDRESS NO_AT_BRIDGE WAYLAND_DISPLAY SESSION_MANAGER
export LC_ALL=C.UTF-8 LANGUAGE=en GDK_BACKEND=x11 GSETTINGS_BACKEND=memory
xvfb-run -a dbus-run-session -- /usr/bin/python3 -I "$here/fixtures/service_settings.py" "$binary"
