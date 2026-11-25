#!/usr/bin/env bash
# Copy exported EML files. Source removal requires explicit selected filenames.
set -euo pipefail
umask 077

usage() {
    printf 'Usage: %s --serial SERIAL [--output DIRECTORY] [--delete] [--] [NAME.eml ...]\n' "${0##*/}"
}
serial=
output=./eml-files
delete=false
while (( $# )); do
    case "$1" in
        --serial|--output)
            if (( $# < 2 )); then usage >&2; exit 2; fi
            if [[ "$1" == --serial ]]; then serial=$2; else output=$2; fi
            shift 2 ;;
        --delete) delete=true; shift ;;
        -k|--keep) delete=false; shift ;;
        -h|--help) usage; exit 0 ;;
        --) shift; break ;;
        -*) usage >&2; exit 2 ;;
        *) break ;;
    esac
done
if [[ -z "$serial" ]] || { $delete && (( $# == 0 )); }; then
    usage >&2
    exit 2
fi
adb_target=(adb -s "$serial")
source=/sdcard/Download

shell_quote() {
    local text=$1
    printf "'%s'" "${text//\'/\'\\\'\'}"
}

mkdir -p -- "$output"
scratch=$(mktemp -d -- "$output/.eml-copy.XXXXXXXX")
trap 'rm -rf -- "$scratch"' EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
names=("$@")
if (( ${#names[@]} == 0 )); then
    "${adb_target[@]}" exec-out "find '$source' -maxdepth 1 -type f -name '*.eml' -print0" > "$scratch/list"
    mapfile -d '' -t paths < "$scratch/list"
    for path in "${paths[@]}"; do
        if [[ "$path" != "$source/"* ]]; then
            printf 'Unexpected path returned from Downloads.\n' >&2
            exit 1
        fi
        names+=("${path#"$source/"}")
    done
fi
for name in "${names[@]}"; do
    if [[ "$name" != *.eml || "$name" == */* || "$name" == .eml ]]; then
        printf 'Expected an exported EML filename without a directory.\n' >&2
        exit 2
    fi
done

failed=0
copied=0
deleted=0
for name in "${names[@]}"; do
    remote="$source/$name"
    quoted=$(shell_quote "$remote")
    local_file="$output/$name"
    if [[ -e "$local_file" || -L "$local_file" ]]; then
        printf 'Skipping existing output: %s\n' "$local_file" >&2
        failed=1
        continue
    fi
    if ! "${adb_target[@]}" shell "test -f $quoted && test ! -L $quoted" ||
        ! "${adb_target[@]}" pull "$remote" "$scratch/file" >/dev/null ||
        ! ln -T -- "$scratch/file" "$local_file"; then
        printf 'Could not copy %s.\n' "$name" >&2
        rm -f -- "$scratch/file"
        failed=1
        continue
    fi
    rm -- "$scratch/file"
    copied=$((copied + 1))
    if $delete; then
        local_hash=$(sha256sum < "$local_file")
        local_hash=${local_hash%% *}
        if "${adb_target[@]}" shell "test -f $quoted && test ! -L $quoted &&
            sum=\$(sha256sum < $quoted) && test \"\${sum%% *}\" = '$local_hash' && rm -- $quoted"; then
            deleted=$((deleted + 1))
        else
            printf 'Source changed or could not be removed: %s\n' "$name" >&2
            failed=1
        fi
    fi
done
printf 'Copied %s file(s), removed %s source file(s).\n' "$copied" "$deleted"
exit "$failed"
