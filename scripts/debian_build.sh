#!/usr/bin/env bash
# Build Email with an existing JDK and Android SDK on Debian.
set -euo pipefail

repo_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd -P)

if [[ -n ${JAVA_HOME:-} ]]; then
    java="$JAVA_HOME/bin/java"
else
    java=$(command -v java || true)
fi
if [[ -z "$java" || ! -x "$java" ]]; then
    printf 'Set JAVA_HOME or install Java 21 or newer on PATH.\n' >&2
    exit 1
fi
if ! java_settings=$("$java" -XshowSettings:properties -version 2>&1); then
    printf 'Unable to inspect the Java installation.\n' >&2
    exit 1
fi
java_major=$(awk '$1 == "java.specification.version" && $2 == "=" { print $3; exit }' <<<"$java_settings")
if [[ ! "$java_major" =~ ^[0-9]+$ ]] || (( java_major < 21 )); then
    printf 'Email requires Java 21 or newer.\n' >&2
    exit 1
fi

sdk=${EMAIL_ANDROID_SDK:-${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}}
if [[ -z "$sdk" || ( ! -f "$sdk/platforms/android-37/android.jar" && ! -f "$sdk/platforms/android-37.0/android.jar" ) ]]; then
    printf 'Set EMAIL_ANDROID_SDK or ANDROID_HOME to an SDK with Android platform 37.\n' >&2
    exit 1
fi
export ANDROID_HOME
ANDROID_HOME=$(cd -- "$sdk" && pwd -P)
export ANDROID_SDK_ROOT=$ANDROID_HOME

cd -- "$repo_dir"
exec ./gradlew :app-email:assembleFossDebug "$@"
