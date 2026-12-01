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

`./gradlew :app:assemble` builds the release APK (`app.smallthings.email`) and the debug APK (`app.smallthings.email.debug`). For an unsigned, nondebuggable update to an existing `app.smallthings.email.debug` installation, run `./gradlew -PbuildOptimizedDelivery=true :app:assembleFossDelivery`.

Build the separate instrumentation test APK explicitly with `./gradlew :app:assembleFossDebugAndroidTest`. Synthetic visual and reader fixtures use a disposable QA checkout. [Testing guide](docs/contributing/testing-guide.md)

Add `-PoptimizeDebug=true` to enable code and resource shrinking for the debug APK.
Use the existing dependency cache and resource limits described in [AGENTS.md](AGENTS.md).
DC/RD is a physical-device testing connection, not a build environment.

Build `:app` and run focused tests for changed behavior. Keep account
data and settings formats compatible. Test fixtures must use an isolated application
ID; do not clear or replace personal account data.

## Local native message reader candidate

Use `-PnativeMessageReader=true` with the unsigned debug build to select
the arm64 native message body in this branch. The regular reader remains
the default. The native candidate uses Mail's attachment and approved
image resolver and the existing selected-body frame checks. The bundled
AAR was built from local Blitz fork commit `feeac22`. It uses Mail’s existing jsoup dependency for HTML parsing.
Tap **Show pictures** to load remote HTTPS images for the current message.
The reader reuses the prepared text and resolves inline attachments locally.
The upstream licenses and modified Stylo source are retained in that fork.

## Development references

- [Agent and project instructions](AGENTS.md)
- [Native UI source pin](third_party/native-ui/README.md)
- [MCP interface](docs/MCP.md)
- [Historical verification records](docs/verification/)

Verification records apply only to their recorded source revision and variant.
They do not establish that the current checkout has been built or tested.

## License and provenance

The existing [LICENSE](LICENSE) and [NOTICE](NOTICE) remain in force. Dependencies
retain their own licenses and attribution. See [source provenance](docs/FORK_PROVENANCE.md).
