#!/usr/bin/env bash
# Capture a specified Android display without changing SystemUI state.
set -euo pipefail
umask 077

usage() {
    printf 'Usage: %s --serial SERIAL --display PHYSICAL_ID [--output FILE]\n' "${0##*/}"
}
serial=
display=
output=
while (( $# )); do
    case "$1" in
        --serial|--display|--output)
            if (( $# < 2 )); then usage >&2; exit 2; fi
            case "$1" in
                --serial) serial=$2 ;;
                --display) display=$2 ;;
                --output) output=$2 ;;
            esac
            shift 2
            ;;
        -h|--help) usage; exit 0 ;;
        *) usage >&2; exit 2 ;;
    esac
done
if [[ -z "$serial" || ! "$display" =~ ^[0-9]+$ ]]; then
    usage >&2
    exit 2
fi

output=${output:-./adb-screenshots/$(date +'%Y-%m-%d_%H-%M-%S').png}
directory=$(dirname -- "$output")
mkdir -p -- "$directory"
temporary=$(mktemp -- "$directory/.screencap.XXXXXXXX")
trap 'rm -f -- "$temporary"' EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
adb -s "$serial" exec-out screencap -d "$display" -p > "$temporary"
if [[ $(od -An -v -tx1 -N8 -- "$temporary" | tr -d '[:space:]') != 89504e470d0a1a0a ]]; then
    printf 'The specified display did not return a PNG.\n' >&2
    exit 1
fi
if ! ln -T -- "$temporary" "$output"; then
    printf 'Could not create screenshot without overwriting %s.\n' "$output" >&2
    exit 1
fi
printf 'File: %s\n' "$output"
