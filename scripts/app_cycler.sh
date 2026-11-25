#!/usr/bin/env bash
# Repeatedly launch and stop the specified app on an explicit device and display.
set -euo pipefail

usage() {
    printf 'For non-default displays, PACKAGE must be the isolated app.smallthings.email.visual fixture.\n'
    printf 'Usage: %s --serial SERIAL --display ID PACKAGE [ITERATIONS] [LOAD_WAIT_SECONDS]\n' "${0##*/}"
}
serial=
display=
while (( $# )); do
    case "$1" in
        --serial|--display)
            if (( $# < 2 )); then usage >&2; exit 2; fi
            if [[ "$1" == --serial ]]; then serial=$2; else display=$2; fi
            shift 2
            ;;
        -h|--help) usage; exit 0 ;;
        --) shift; break ;;
        -*) usage >&2; exit 2 ;;
        *) break ;;
    esac
done
package=${1:-}
iterations=${2:-5}
load_wait=${3:-5}
if (( $# < 1 || $# > 3 )) || [[ -z "$serial" || ! "$display" =~ ^[0-9]+$ ||
    ! "$package" =~ ^[A-Za-z0-9_]+(\.[A-Za-z0-9_]+)+$ ||
    ! "$iterations" =~ ^[1-9][0-9]*$ || ! "$load_wait" =~ ^(0|[1-9][0-9]*)$ ]]; then
    usage >&2
    exit 2
fi
if [[ "$display" =~ [1-9] && "$package" != app.smallthings.email.visual ]]; then
    printf 'A private-display cycle requires the isolated app.smallthings.email.visual fixture; force-stop affects all displays.\n' >&2
    exit 2
fi
adb_target=(adb -s "$serial")
launch_attempted=false
cleanup() {
    local status=$?
    if $launch_attempted; then
        "${adb_target[@]}" shell am force-stop "$package" >/dev/null || (( status != 0 )) || status=1
    fi
    exit "$status"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

for ((cycle=1; cycle<=iterations; cycle++)); do
    stamp=$("${adb_target[@]}" shell "date '+%m-%d %H:%M:%S.%N'")
    stamp=${stamp%$'\r'}
    if [[ ! "$stamp" =~ ^[0-9]{2}-[0-9]{2}\ [0-9]{2}:[0-9]{2}:[0-9]{2}\.[0-9]{3,}$ ]]; then
        printf 'Unable to record the device log timestamp.\n' >&2
        exit 1
    fi
    printf 'Cycle %s/%s\n' "$cycle" "$iterations"
    launch_attempted=true
    start=$("${adb_target[@]}" shell am start -W --display "$display" -a android.intent.action.MAIN \
        -c android.intent.category.LAUNCHER -p "$package")
    if ! grep -Fxq 'Status: ok' <<<"${start//$'\r'/}"; then
        printf 'Launch did not complete successfully on the specified display.\n' >&2
        exit 1
    fi
    sleep "$load_wait"
    crash_log=$("${adb_target[@]}" logcat -b crash -v brief -d -T "${stamp:0:18}")
    if awk -v package="$package" '
        match($0, /Process: [^,]+, PID: [0-9]+/) {
            name=substr($0, RSTART+9, RLENGTH-9)
            sub(/, PID: .*/, "", name)
            if (name==package || index(name,package ":")==1) crashed=1
        }
        END { exit !crashed }
    ' <<<"$crash_log"; then
        printf 'Detected a crash for %s in cycle %s.\n' "$package" "$cycle" >&2
        exit 1
    fi
    "${adb_target[@]}" shell am force-stop "$package" >/dev/null
    launch_attempted=false
    if (( cycle < iterations )); then sleep 2; fi
done
printf 'Completed %s cycles successfully.\n' "$iterations"
