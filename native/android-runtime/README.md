# Android native runtime

Mail builds one API 28, 16 KiB-aligned `libsmallthingz_ui_jni.so` for each of its four Android ABIs. The ordinary app build generates the selected platform bindings and upstream notices under the app build directory. `source.json` pins the component SDK. `engine.json` pins the Rust UI engine. The Date/Time Format route links the public `native-ui` crate with raster disabled and uses its anchored dropdown session and geometry. The selected components, release inputs and expected output hashes are in `artifacts.json`.

For a Linux source build, put Cargo and rustc nightly-2026-11-25 on PATH and install the Rust targets `aarch64-linux-android`, `armv7-linux-androideabi`, `i686-linux-android` and `x86_64-linux-android`. Install NDK r27d under the Android SDK, or use `-PmailNativeNdkToolchain=/path/to/ndk/toolchains/llvm/prebuilt/linux-x86_64`. The first portable source lookup uses normal private Git access. To reuse an exact clean checkout, pass `-PmailPortableUiSource=/path/to/native-ui-components`. Pass `-PmailNativeUiEngineSource=/path/to/native-ui` to select an existing engine checkout. An online source build populates the Cargo registry with the versions in `Cargo.lock`. Offline mode requires both checkouts and the cached Rust dependencies.

Run the normal app assembly task. To generate just its native inputs, run the following from the Mail repository.

```sh
./gradlew :app:generateMailNativeBindings :app:generateMailNativeLibraries
```

A release pipeline that has already produced the four registered libraries can pass `-PmailNativeDistribution=/path/to/jniLibs`. Each library is verified before staging. Source and distribution builds share the same expected output hashes. Both generators have normal Gradle inputs and outputs for incremental builds.

Mail's Rust JNI adapters are in `../mail-jni`. Each component in
`components.json` selects its adapters by Cargo feature; they export the existing
JVM names from the same shared library. `../mail-backend` owns the portable
operations. The hashes in `artifacts.json` identify a particular qualified
release, not the Rust adapter sources in this migration. A new release needs
matching source and library hashes for all four ABIs before it can be staged;
an older prebuilt is not a substitute.

For a Linux JVM host build, run `build.py --abi host` with `--component` for each registered component, `--out` for the output directory, and a host JDK in `JAVA_HOME`. Use `--host-prebuilt` to reuse an exact previously generated host ELF.

To fingerprint working-tree inputs and verify the registered local producer inputs, run this at the Mail repository root. Keep the output outside the working tree.

```sh
python3 scripts/fingerprint-build-inputs.py --output /tmp/mail-inputs.json
```

Add `--native-ui-dir /path/to/native-ui`, `--native-ui-components-dir /path/to/native-ui-components` and `--native-distribution /path/to/jniLibs` to verify clean pinned source checkouts, binding and notice bytes, and the four Android libraries. Use `--native-host /path/to/host/libsmallthingz_ui_jni.so` to verify the Linux test library. Local audits run offline. Supply `--compare /path/to/previous.json` to report changed input paths.
