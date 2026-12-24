# Mail renderer

Mail supplies sanitized, themed HTML. The Android reader passes its UTF-8 bytes and viewport to Rust through JNI. The portable `render_html` entry in `src/lib.rs` uses html5ever to build the reader's bounded tree and Stylo to resolve CSS. It returns the styled view wire and paragraph-flow hint together.

The compact projection API preserves its strict compatibility signal, `HtmlRenderError::UseHost`. The Android reader uses the same Rust tree builder in non-scripting HTML5 recovery mode. It accepts syntax repairs without calling a second parser. Input size, retained bytes, node and depth limits, omitted subtrees, stylesheet limits and extended-layout requirements still apply. Unrepresentable content goes to the existing extended reader. The old jsoup wire encoder is a host-only test reference, not the application's rendering fallback. Exact recovery parity requires post-cutover qualification. Android supplies system font measurements, shapes and draws text, and handles interaction. Mail owns image consent, attachments and link actions.

Mail carries the Blitz mail fork at `5e402fab620d2d151d47bd22b4482f1163c18262`, derived in part from [Blitz 80a8437](https://github.com/DioxusLabs/blitz/tree/80a843780b83862be28751bfe5c0c062440bfe92). Three Blitz-derived Rust modules are reconstructed from four pinned upstream files and `upstream/blitz.patch`. The producer checks the source and resulting module hashes before selecting the tree under `third_party/blitz`. To upgrade, update the original revision, regenerate the diff from the reviewed fork, and update both sets of hashes. The MIT and Apache-2.0 licenses are in this directory. `vendor/stylo.patch` applies Mail's CSS profile to the published Stylo 0.24.0 crate. The source pin and MPL-2.0 license accompany the patch. The app ships its dependency notices in `assets/legal/mail-renderer-NOTICES.txt`.

## Historical Android renderer

MyMail now uses the restricted Android system WebView. The app no longer
applies this directory’s Gradle plugin or ships the Blitz/Stylo AAR. The
following describes the earlier build. Its retired Android harness is kept
in `tests/legacy-android` for reference. The shared contrast sources and
`reader-document` remain in use.


The normal Gradle app dependency runs `:app:generateMailRenderer`. With no prebuilt AAR, it builds the Java wrapper and all four Android native libraries. When supplied with a prebuilt AAR, it verifies and stages the qualified artifact for the matching source fingerprint. A source change or `-PmailRendererFromSource=true` selects compilation. The existing AAR qualification predates this Rust producer; it does not qualify the new output. The result lives under `app/build/generated/mail-renderer`. To supply the exact qualified artifact from a shared cache, use `-PmailRendererAar=/path/to/blitz-android-host.aar`.

Install JDK 21, host Rust 1.89 or newer, OpenSSL, curl, tar, patch, the Android SDK platform `platforms;android-37.0` revision 2, NDK r27d, and the pinned Rust toolchain with rust-src. The compiler uses API 37; native deployment and minimum device support stay at API 28. Gradle supplies jsoup 1.24.1. The source build uses the same release profile, rebuilt standard library, panic handling and 16 KiB linker alignment as the qualified build.

```sh
rustup toolchain install nightly-2026-11-25 --profile minimal --component rust-src
./gradlew :app:generateMailRenderer -PmailRendererFromSource=true
```

Set `ANDROID_JAR` or `ANDROID_NDK_HOME` for nonstandard SDK locations. For offline builds, cache the Cargo dependencies, including the build-std dependencies, and set `MAIL_STYLO_CRATE` to the original Stylo crate or place it in Cargo's registry cache. A cold offline Blitz build also needs `MAIL_BLITZ_SOURCE` pointing to that upstream checkout or the four checksum-addressed files under `third_party/blitz-input-<revision>/`. Cargo reuses `CARGO_TARGET_DIR` (default `target/`), and Gradle tracks renderer inputs and output for incremental app builds.

For a build that fits one Android target at a time, add `-PmailRendererSerialScratch=true` (or `--serial-scratch` for the producer’s `build` command). The producer creates its own temporary Cargo target directory beside the output AAR. It keeps the host build tools between ABIs and releases each ABI's intermediate files after saving the linked library.

## Distribution resources

`:app:generateMailRendererNotices` collects exact license and notice texts from the locked renderer crates, including Mail’s Stylo fork. `runtime-notices.json` pins the additional sources used by the Android Rust standard library, compiler builtins, shared-library startup and unwinder. Identical texts are grouped or referenced in the app’s existing `assets/legal` directory. When updating the Rust toolchain or NDK, compare the four target build graphs and refresh these pins.

`:app:generateMailWidgetPreview` uses the original xxhdpi launcher artwork from the Thunderbird commit in `docs/FORK_PROVENANCE.md`. Both distribution tasks invoke the Rust producer in `scripts/distribution-inputs` through Cargo (override its executable with `CARGO`). Run both tasks once online to populate `$GRADLE_USER_HOME/caches/mail-distribution-inputs` and the producer's Cargo dependencies. Each payload cache filename is the input SHA-256. Preseeded payload and Cargo dependency caches support `--offline`; both Cargo and the producer receive the offline flag. The notice task also reads registry archives from the Cargo cache.

## Host library and wire tests

From this directory, prepare the verified dependency, then use ordinary Cargo commands. Projection decoder fixtures run directly against the portable Rust decoder. The optional Java parser compatibility tests require JDK 21 and `JSOUP_JAR`; select them explicitly as below. Android carrier compatibility checks additionally require a matching host JNI library, which the Android build does not provide. An Android AAR library cannot be loaded into a host JVM.

```sh
rustc --edition=2024 producer/main.rs -o /tmp/mail-renderer-producer
/tmp/mail-renderer-producer prepare --root "$PWD"
cargo +nightly-2026-11-25 build --locked --lib
cargo +nightly-2026-11-25 test --locked
JSOUP_JAR=/path/to/jsoup-1.24.1.jar cargo +nightly-2026-11-25 test --locked --test render -- --ignored --skip android_carriers
```
