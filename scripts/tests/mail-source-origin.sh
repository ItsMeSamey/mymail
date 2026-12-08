#!/bin/sh
# Isolated fixtures; no application build, network or device.
set -eu
src=$(cd "$(dirname "$0")/.." && pwd)/mail-source-origin.rs
d=$(mktemp -d)
trap 'rm -rf "$d"' EXIT
rustc --edition=2021 "$src" -o "$d/tool"
# Do not let a caller's Git index, object directory, config, or hooks escape the fixture.
fixture_git() { env -i PATH="$PATH" HOME="$d" GIT_CONFIG_NOSYSTEM=1 git "$@"; }
fixture_git init -q --template= "$d/repo"
cd "$d/repo"
commit() { fixture_git add -A; fixture_git -c user.name=Test -c user.email=test@example.invalid -c commit.gpgSign=false commit -qm fixture; fixture_git rev-parse HEAD; }
check() {
    want=$1 msg=$2; shift 2; rc=0
    "$d/tool" "$PWD" "$@" >"$d/log" 2>&1 || rc=$?
    if [ "$rc" != "$want" ] || ! grep -Fq "$msg" "$d/log"; then cat "$d/log" >&2; exit 1; fi
}
mkdir -p tests tooling
printf 'fn main() {}\n' >main.rs
touch 'tooling/Kotlin Recipes.txt' tests/model.java.txt
clean=$(commit)
touch tests/a.kt tooling/build.kts 'tooling/line
break.JAVA'
dirty=$(commit)
rm tests/a.kt tooling/build.kts 'tooling/line
break.JAVA'
check 1 '3 tracked managed-source paths' "$dirty"
check 2 'release origin not proven' "$clean"
printf 'mail-managed-inputs-v1\t%s\nkotlin\tgenerated/pretend.rs\n' "$clean" >"$d/w"
check 1 'witness reports kotlin input' "$clean" "$d/w"
check 1 'tracked blocker remains' "$dirty" "$d/w"
printf 'mail-managed-inputs-v1\t%s\n' "$clean" >"$d/w"
check 2 'empty witness' "$clean" "$d/w"
check 2 'expected full commit' HEAD
check 2 'git:' "$(fixture_git rev-parse "$clean^{tree}")"
printf 'mail-managed-inputs-v1\t%s\njava\tgenerated.ok\n' "$dirty" >"$d/w"
check 2 'wrong witness version or commit' "$clean" "$d/w"
printf 'mail-managed-inputs-v1\t%s\njava\tgenerated.ok\nrust\tbad\n' "$clean" >"$d/w"
check 2 'invalid managed-input witness' "$clean" "$d/w"
fixture_git replace "$dirty" "$clean"
GIT_DIR="$d/nonexistent" check 1 '3 tracked managed-source paths' "$dirty"
