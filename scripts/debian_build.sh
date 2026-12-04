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
if [[ ${1:-} != --delivery ]]; then
    exec ./gradlew :app:assembleFossDebug "$@"
fi
shift

# Keep the release input and ABI selection identical in all Gradle processes.
options=(--no-daemon --max-workers=1 --no-parallel --console=plain --no-configuration-cache
    -Dorg.gradle.unsafe.isolated-projects=false -Dorg.gradle.isolated-projects=false
    -Pkotlin.compiler.execution.strategy=in-process -PbuildOptimizedDelivery=true
    -I scripts/runtime-notices.init.gradle -PemailNoticeVariant=fossDelivery)
# Gradle's output journal lock must use the same path as its cache directory.
if [[ -L .gradle && -d .gradle ]]; then
    options+=("--project-cache-dir=$(cd -- .gradle && pwd -P)")
fi
for option in "$@"; do
    case "$option" in
        --offline|--no-build-cache|--info|--stacktrace|-PdeliveryArm64=true|-PmailPortableUiSource=?*|-PmailNativeUiEngineSource=?*|-PmailNativeDistribution=?*|-PmailNativeNdkToolchain=?*)
            options+=("$option") ;;
        *) printf 'Unsupported delivery option: %s\n' "$option" >&2; exit 2 ;;
    esac
done

mkdir -p build/reports/delivery
receipt=$(mktemp -d "$repo_dir/build/reports/delivery/run.XXXXXXXX")
printf 'Delivery build receipts: %s\n' "$receipt"
printf '%s\n' "${options[@]}" > "$receipt/options"
phase=source
trap 'printf "%s exit=%s\n" "$phase" "$?" >> "$receipt/status"' EXIT
revision=$(git rev-parse HEAD)
tree=$(git rev-parse "$revision^{tree}")
printf '%s %s\n' "$revision" "$tree" > "$receipt/source"
verify_source() {
    local head changes
    head=$(git rev-parse HEAD)
    changes=$(git status --porcelain --untracked-files=all)
    if [[ $head != "$revision" || -n $changes ]]; then
        printf 'Delivery requires the same clean revision throughout: %s\n' "$revision" >&2
        exit 1
    fi
}

run_phase() {
    local name=$1 heap=$2 inventory=$3
    shift 3
    phase="source-before-$name"
    verify_source
    phase=$name
    ./gradlew "${options[@]}" "-Dorg.gradle.jvmargs=-Xmx${heap}m -XX:ActiveProcessorCount=2 -Dfile.encoding=UTF-8" \
        "-PemailNoticeReport=$receipt/$inventory" :app:writeEmailRuntimeArtifactInventory :app:dependencyGuard \
        "$@" 2>&1 | tee "$receipt/$name.log"
    printf '%s exit=0\n' "$name" >> "$receipt/status"
}

run_phase resources 2450 resources-runtime.json \
    :app:processFossDeliveryResources :app:compileFossDeliveryKotlin :app:compileFossDeliveryJavaWithJavac
run_phase shrink 2500 shrink-runtime.json \
    :app:minifyFossDeliveryWithR8 :app:l8DexDesugarLibFossDelivery :app:compileFossDeliveryArtProfile
phase=runtime-inventory
cmp "$receipt/resources-runtime.json" "$receipt/shrink-runtime.json"
phase=shrink-mapping
sha256sum app/build/outputs/mapping/fossDelivery/mapping.txt > "$receipt/r8-mapping.sha256"
run_phase lint 1800 lint-runtime.json :app:lintVitalFossDelivery
phase=verify-lint
cmp "$receipt/shrink-runtime.json" "$receipt/lint-runtime.json"
sha256sum --check "$receipt/r8-mapping.sha256"
run_phase package 1700 runtime.json :app:assembleFossDelivery
phase=runtime-inventory
cmp "$receipt/lint-runtime.json" "$receipt/runtime.json"
phase=package-mapping
sha256sum --check "$receipt/r8-mapping.sha256"
phase=final-source
verify_source
phase=complete
