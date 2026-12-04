# Email

Email is an Android mail client fork with application ID `app.smallthings.email`.
It uses SmallThingz Native UI and Android Views while retaining the mail engine,
account storage, OAuth/client identity profiles, and compatible settings import/export.

All build variants use version `0.1.0` and internal version code `4`.

## Build

Use JDK 21 and the Android SDK in the connected cloud development environment.
The application module is `:app`. Run this command to build an unsigned debug APK.

```sh
./gradlew -PunsignedDebug=true :app:assembleFossDebug
```

Mail builds from one Gradle project, `:app`. It contains the mail engine, backend implementations, storage, screens, widgets, resources, tests, and build variants. SmallThingz Native UI is a pinned external AAR. [Source layout](docs/architecture/module-organization.md)

`./gradlew :app:assemble` builds the release APK (`app.smallthings.email`) and the debug APK (`app.smallthings.email.debug`). For an unsigned, nondebuggable update to an existing `app.smallthings.email.debug` installation, use `./scripts/debian_build.sh --delivery` from a clean checkout on the 8 GiB cloud builder. It compiles resources and sources, shrinks with R8, runs release lint, and assembles the APK in four separate Gradle processes. The script prints the directory containing the source revision, runtime notice inventory and phase logs. To also produce a standalone APK for an arm64-only phone, pass `-PdeliveryArm64=true` to the same delivery command. The output directory contains both the arm64 APK and the universal APK. Use the existing app signing key to update a matching phone.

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
- [Native UI source pin](third_party/native-ui/README.md)
- [MCP interface](docs/MCP.md)
- [Requirements and evidence](docs/requirements.md)
- [Build and installation receipts](docs/verification/latest-increment.md)

Verification records apply only to their recorded source revision and variant.
They do not establish that the current checkout has been built or tested.

## License and provenance

The existing [LICENSE](LICENSE) and [NOTICE](NOTICE) remain in force. Dependencies
retain their own licenses and attribution. See [source provenance](docs/FORK_PROVENANCE.md).
