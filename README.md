# Email

Email is the temporary name of this Android mail client fork. Its application ID is
`app.smallthings.email`.

Every build variant uses version `0.1.0` and internal version code `4`. Both stay
fixed until explicitly changed by the user; builds do not append version suffixes.
The code remains `4` so existing test installs can update without resetting data.

The UI uses SmallThingz Native UI and Android Views. The fork retains
the mail engine, account storage, compatible settings import/export, and selected
OAuth/client identity profiles. Telemetry, donation/support surfaces and About
screens are removed.

## Build

Edit and commit on CM, push to Git, then build on RD in
`/mnt/downloads/dev/ai/email` with JDK 21 and the Android SDK.
The application module is `app-email`.

```sh
./gradlew --max-workers=4 -PunsignedDebug=true :app-email:assembleFossDebug
```

Add `-PoptimizeDebug=true` for code and resource shrinking in the debug APK.
Transfer the APK back to CM, verify its hash, sign with the existing key, and
install and test on the physical device while preserving app data. Signing keys
stay on CM.

## Status and verification

Current source is `462010de`, containing reviewed corrections for the 132 errors
reported by full release lint at `8817db8`. The next build/full-lint result is
pending. The `8817db8` release and corrected test APK assemblies succeeded,
but explicit `lintFossRelease` failed with 132 errors, 4,249 warnings and two hints.

The installed optimized debug remains `08e6098`, version 0.1.0/code 4, at
13,160,344 signed bytes. Its 48 selected unit-test bodies and artifact-specific
old-producer Java/nested-Bundle proof passed. The historical `bf2c77b` release
measured 7,654,895 unsigned or 7,664,047 signed bytes and passed assembly/
`lintVital`; that was not a full release lint pass. Its separate 193-case
qualification remains revision-bound evidence, not a current full-suite result.

The first isolated MCP attempt stopped before installation after a queue/freshness
timeout. The corrected fixture installed, but instrumentation returned no JUnit
result; validation failed and QA packages were removed. A targeted Google
callback lookup found only the debug app's AppAuth receiver. Actual physical UI
and live-provider completion remain unverified. No speed, memory or complete visual-parity
improvement is claimed.

See [current fork status](docs/verification/current-fork-status.md) for artifact
identities, exact test scope and remaining checks.

- [Visual comparison record](docs/VISUAL_PARITY.md)
- [Upstream bug ledger](docs/UPSTREAM_BUGS.md)
- [Independent reviews](docs/reviews/)
- [Verification evidence](docs/verification/)

Build the affected application first, then run focused tests for changed behavior.
Keep original settings file formats and existing account data compatible.

## License and provenance

The existing [LICENSE](LICENSE) and [NOTICE](NOTICE) are unchanged. Dependencies
retain their own licenses and attribution. Historical source references and
functional OAuth/client identity values are preserved where required; they are
not the app's branding.

See [source provenance](docs/FORK_PROVENANCE.md) and [agent instructions](AGENTS.md).
