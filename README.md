# Email

Email is an Android mail client fork with application ID `app.smallthings.email`.
It uses SmallThingz Native UI and Android Views while retaining the mail engine,
account storage, OAuth/client identity profiles, and compatible settings import/export.

There is also a [native Rust desktop alpha for Linux and Windows](native/mail-desktop/README.md). It reads local Mail profiles and supports explicit desktop sync sources; it does not yet replace Android’s account sign-in or sending flows.

All build variants use version `0.1.0` and internal version code `4`.

## Build

Use JDK 21 and the Android SDK in the connected cloud development environment.
The launchers cache the official Gradle Wrapper in the Gradle user home. They verify its SHA-256 before running it, using the wrapper bundled in a matching cached Gradle distribution or fetching it from the official Gradle release tag. When updating Gradle, update both SHA-256 pins in [gradle-wrapper.properties](gradle/wrapper/gradle-wrapper.properties).
The application module is `:app`. Run this command to build an unsigned debug APK.

```sh
./gradlew -PunsignedDebug=true :app:assembleFossDebug
```

Mail builds from one Gradle project, `:app`. Its UI build inputs come from the pinned `SmallThingz/native-ui` and `SmallThingz/native-ui-components` sources. App code that still imports the former Kotlin UI requires migration before an APK can be built. Gradle generates the selected Android bindings and builds one aggregate JNI library per ABI. An existing clean checkout of the pinned producer can be supplied with `-PmailPortableUiSource=/path/to/native-ui-components`. A release build can also stage the four verified libraries with `-PmailNativeDistribution=/path/to/jniLibs`. [Source layout](docs/architecture/module-organization.md) · [Portable runtime build](native/android-runtime/README.md) · [Producer pin](native/android-runtime/source.json)

The portable UI handles presentation for the Home account and folder chooser, Storage overview, primary Inbox rows, composer and new-mail notifications. Those routes use feature mask `31`. The separate portable reader presentation bit `32` is disabled. In the Inbox, Android Views handle input, styled text and resources.

`./gradlew :app:assemble` builds the release APK (`app.smallthings.email`) and the debug APK (`app.smallthings.email.debug`). For an unsigned, nondebuggable update to an existing `app.smallthings.email.debug` installation, use `cargo run --locked --manifest-path scripts/mail-tools/Cargo.toml -- debian-build --delivery` from a clean checkout on the 8 GiB cloud builder. It compiles resources and sources, shrinks with R8, runs release lint, and assembles the APK in four separate Gradle processes. The script prints the directory containing the source revision, runtime notice inventory and phase logs. To also produce a standalone APK for an arm64-only phone, pass `-PdeliveryArm64=true` to the same delivery command. The output directory contains both the arm64 APK and the universal APK. Use the existing app signing key to update a matching phone.

Build the separate instrumentation test APK explicitly with `./gradlew :app:assembleFossDebugAndroidTest`. Synthetic visual and reader fixtures use a disposable QA checkout. [Testing guide](docs/contributing/testing-guide.md)

Add `-PoptimizeDebug=true` to enable code and resource shrinking for the debug APK.
Use the existing dependency cache and resource limits described in [AGENTS.md](AGENTS.md).
DC/RD is a physical-device testing connection, not a build environment.

Build `:app` and run focused tests for changed behavior. Keep account
data and settings formats compatible. Test fixtures must use an isolated application
ID; do not clear or replace personal account data.

## Native message reader

The message reader uses the native Android mail renderer on Android 9 and newer.
Embedded CSS is resolved by Stylo. Android views handle layout, fonts and raster images.
Mail opens messages that exceed native document limits or need multi-row table cells in a restricted Android WebView. That view uses the same image consent as the native reader.
Tap **Show pictures** to allow remote images for the selected message.
The renderer source and Android rebuild instructions are in
[the mail renderer directory](native/mail-renderer/README.md).

## Development references

- [Agent and project instructions](AGENTS.md)
- [MCP interface](docs/MCP.md)
- [Requirements and evidence](docs/requirements.md)
- [Build and installation receipts](docs/verification/latest-increment.md)

Verification records apply only to their recorded source revision and variant.
They do not establish that the current checkout has been built or tested.

## License and provenance

The existing [LICENSE](LICENSE) and [NOTICE](NOTICE) remain in force. Dependencies
retain their own licenses and attribution. See [source provenance](docs/FORK_PROVENANCE.md).
