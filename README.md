# MyMail

MyMail uses Kotlin Android Views and a [Qt 6 Widgets desktop client](desktop/README.md).
The Android application ID stays `app.smallthings.email` for update compatibility.
The shared Rust backend uses [Pimalaya](https://github.com/pimalaya/io-email)
for mailbox access and [MailCraft](https://github.com/UCSLabs/mailcraft) for MIME.
The migration is in progress. Android uses Pimalaya during IMAP setup and for
plain, unprefixed folder discovery. Rust builds SMTP envelopes with io-smtp and
numbered POP3 commands with pop3-codec. Extended LIST, subscriptions, message
sync, Android transport sessions and offline storage still use legacy code.
The [previous desktop client](native/mail-desktop/README.md) retains account setup and sync flows during the transition.

All build variants use version `0.1.0` and internal version code `4`.

## Build

Initialize the pinned Kotlin UI and MailCraft sources with `git submodule update --init --depth 1`. Use JDK 21 and the Android SDK in the connected cloud development environment.
The launchers cache the official Gradle Wrapper in the Gradle user home. They verify its SHA-256 before running it, using the wrapper bundled in a matching cached Gradle distribution or fetching it from the official Gradle release tag. When updating Gradle, update both SHA-256 pins in [gradle-wrapper.properties](gradle/wrapper/gradle-wrapper.properties).
The application module is `:app`. Run this command to build an unsigned debug APK.

```sh
./gradlew -PunsignedDebug=true :app:assembleFossDebug
```

Kotlin UI provides the Android dropdowns, typography, palette, storage chart and
interaction primitives. The Kotlin control adaptations retain the [upstream
notices](third_party/native-ui-components/NOTICE). The Android JNI crate now
links only mail dependencies. Pinned sources still supply Kotlin views,
translations and license assets during Gradle generation.
[Runtime inputs](native/android-runtime/README.md) must be requalified before APK delivery.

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
