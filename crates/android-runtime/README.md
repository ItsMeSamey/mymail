# Android native runtime

Initialize the pinned MailCraft workspace with `git submodule update --init --depth 1 crates/mailcraft` before resolving the Rust dependency graph. Android uses Pimalaya’s IMAP coroutines on the platform’s authenticated streams. The desktop blocking client and Maildir features are disabled on Android.

Mail builds one API 28, 16 KiB-aligned `libsmallthingz_ui_jni.so` for each of its four Android ABIs. The ordinary app build generates the selected platform bindings and upstream notices under the app build directory. `source.json` pins the component SDK. `engine.json` pins the Rust UI engine. The Kotlin UI library and Android Views own presentation. The engine checkout supplies license files only. The selected components, release inputs and expected output hashes are in `artifacts.json`.

For a Linux source build, put Cargo and rustc nightly-2026-11-25 on PATH and install the Rust targets `aarch64-linux-android`, `armv7-linux-androideabi`, `i686-linux-android` and `x86_64-linux-android`. Install NDK r27d under the Android SDK, or use `-PmailNativeNdkToolchain=/path/to/ndk/toolchains/llvm/prebuilt/linux-x86_64`. The first portable source lookup uses normal private Git access. To reuse an exact clean checkout, pass `-PmailPortableUiSource=/path/to/native-ui-components`. Pass `-PmailNativeUiEngineSource=/path/to/native-ui` to select an existing engine checkout. An online source build uses `producer/Cargo.lock` for the host producer and the outer `Cargo.lock` for the native archive graph. Offline mode requires both checkouts and the cached Rust dependencies.

Run the normal app assembly task. To generate just its native inputs, run the following from the Mail repository.

```sh
./gradlew :app:generateMailNativeBindings :app:generateDebugMailNativeLibraries
```

Debug variants compile the locked Rust backend locally into a separate debug output directory. Each ABI must pass export, architecture, dependency and alignment checks before staging. Selecting a distribution uses the registered checks even in debug. Release and delivery always require the qualified four-ABI registration. The delivery package uses the debug application ID.

The backend JNI adapters live in `../mail-jni`. The component registry selects
mail features and exported JVM methods. The library keeps its existing filename
for compatibility. No Rust UI crate is linked. Kotlin sources in `android/app/src/main`
and the pinned Kotlin bindings provide the controls.

The hashes in `artifacts.json` identify a particular qualified
release, not the Rust adapter sources in this migration. A new release needs
matching source and library hashes for all four ABIs before it can be staged;
an older prebuilt is not a substitute.

The host-side producer is Rust (`producer/Cargo.toml`); Cargo and its locked host dependencies are needed even when staging prebuilt libraries. Its lockfile is separate from the outer `Cargo.lock`, which pins the generated native archive dependency graph.

For a Linux JVM host build, run `cargo run --locked --manifest-path crates/android-runtime/producer/Cargo.toml -- build --abi host` with `--component` for each registered component and `--out` for the output directory. The host uses `CC` (default `cc`) for linking only. JNI types come from the locked `jni-sys` dependency; the producer does not compile C/C++ or need JDK headers. Use `--host-prebuilt` to reuse an exact previously generated host ELF.

To fingerprint working-tree inputs and verify the registered local producer inputs, run this at the Mail repository root. Keep the output outside the working tree.

```sh
cargo run --locked --manifest-path crates/android-runtime/producer/Cargo.toml -- fingerprint --output /tmp/mail-inputs.json
```

Add `--native-ui-dir /path/to/native-ui`, `--native-ui-components-dir /path/to/native-ui-components` and `--native-distribution /path/to/jniLibs` to verify clean pinned source checkouts, binding and notice bytes, and the four Android libraries. Use `--native-host /path/to/host/libsmallthingz_ui_jni.so` to verify the Linux test library. Local audits run offline. Supply `--compare /path/to/previous.json` to report changed input paths.

The Python producer and its directly dependent regressions have been replaced by Rust source. Normal Gradle producer tasks use Rust. The legacy artifact registration is deliberately unchanged: source migration does not qualify new binaries or authorize reuse of older prebuilts. Production staging remains blocked until the complete reviewed producer inputs and matching host/four-ABI outputs are qualified together.

The fingerprint command preserves the admission-first audit contract: an unqualified source cohort fails before emitting a snapshot. It is not a bypass for release registration.

Producer regression source lives under `producer/src/*_tests.rs`. The normal script test runner includes the synthetic Rust suites. The ignored `pinned_archive_locale_regressions` test additionally needs an existing exact clean SDK checkout (via `MAIL_PORTABLE_UI_SOURCE` or the normal offline cache); it never fetches sources. The runner selects it when `MAIL_PORTABLE_UI_SOURCE` is supplied, or it can be selected explicitly with Cargo's `--ignored` test flag.
