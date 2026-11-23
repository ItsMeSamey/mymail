#!/usr/bin/env bash
# Build on ARM64 Android using Termux-native resource tools.
set -euo pipefail
repo_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd -P)
cd -- "$repo_dir"
for tool in java aapt2 aidl; do
    command -v "$tool" >/dev/null || { printf 'Missing Termux tool: %s\n' "$tool" >&2; exit 1; }
done
work_dir=${EMAIL_TERMUX_BUILD_DIR:-"$repo_dir/build/termux"}
mkdir -p "$work_dir/tmp" "$work_dir/android-home"
work_dir=$(cd "$work_dir" && pwd -P)
sdk=${EMAIL_ANDROID_SDK:-${ANDROID_HOME:-"$HOME/.android/sdk"}}
if [[ ! -f "$sdk/platforms/android-37/android.jar" && -f "$repo_dir/../control/.tmp/phone-ui-build/sdk/platforms/android-37/android.jar" ]]; then
    sdk="$repo_dir/../control/.tmp/phone-ui-build/sdk"
fi
if [[ ! -f "$sdk/platforms/android-37/android.jar" ]]; then
    printf 'Set EMAIL_ANDROID_SDK to an Android SDK containing platform 37.\n' >&2
    exit 1
fi
export JAVA_HOME=${JAVA_HOME:-"$(dirname "$(dirname "$(readlink -f "$(command -v java)")")")"}
export ANDROID_HOME=$(cd "$sdk" && pwd -P)
export ANDROID_SDK_ROOT="$ANDROID_HOME"
export ANDROID_USER_HOME="$work_dir/android-home"
export GRADLE_USER_HOME=${EMAIL_GRADLE_USER_HOME:-"$work_dir/gradle-home"}
mkdir -p "$GRADLE_USER_HOME"
# Existing dependencies can be reused without writing another project's cache.
shared_cache="$repo_dir/../control/.tmp/phone-ui-build/gradle-home/caches"
if [[ -d "$shared_cache/modules-2" && -z ${GRADLE_RO_DEP_CACHE:-} ]]; then
    export GRADLE_RO_DEP_CACHE=$(cd "$shared_cache" && pwd -P)
fi
if [[ $# == 0 ]]; then set -- :app-email:assembleFossDebug; fi
exec bash ./gradlew --no-daemon --no-watch-fs --no-parallel --max-workers=2 --console=plain \
    --no-configuration-cache \
    "-Dorg.gradle.jvmargs=-Xmx2400m -XX:MaxMetaspaceSize=768m -Dfile.encoding=UTF-8 -Djava.io.tmpdir=$work_dir/tmp" \
    -Dorg.gradle.native=false -Dorg.gradle.unsafe.isolated-projects=false -Pandroid.builder.sdkDownload=false \
    -Pkotlin.compiler.execution.strategy=in-process \
    "-Pandroid.aapt2FromMavenOverride=$(command -v aapt2)" "$@"
