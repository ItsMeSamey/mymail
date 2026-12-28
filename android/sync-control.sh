#!/bin/sh
set -eu
cd "$(dirname "$0")"
rev=$(cat control-sdk.rev)
case "$rev" in
    ''|*[!a-f0-9]*) echo 'Invalid Control SDK pin' >&2; exit 1 ;;
esac
[ "${#rev}" = 40 ] || { echo 'Invalid Control SDK pin length' >&2; exit 1; }
dir=control-sdk
if [ ! -d "$dir/.git" ]; then
    git clone --no-checkout --filter=blob:none https://github.com/SmallThingz/control.git "$dir"
    git -C "$dir" sparse-checkout set --no-cone "/android/android-mcp-provider/"
else
    [ -z "$(git -C "$dir" status --porcelain)" ] || {
        echo 'Control SDK checkout contains local changes; preserve them before syncing.' >&2
        exit 1
    }
fi
if ! git -C "$dir" cat-file -e "$rev^{commit}" 2>/dev/null; then
    git -C "$dir" fetch --no-tags origin "$rev"
fi
git -C "$dir" checkout --detach "$rev"
[ "$(git -C "$dir" rev-parse HEAD)" = "$rev" ]
[ -z "$(git -C "$dir" status --porcelain)" ]
