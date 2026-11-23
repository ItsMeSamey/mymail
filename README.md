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

The optimized release from `bf2c77b` builds, including release lint, and measures
7,654,895 bytes unsigned or 7,664,047 bytes signed. The latest signed optimized
debug remains the equivalent-production `b174a3c` artifact at 13,172,632 bytes.
Both passed artifact-specific old-producer Java and real nested Bundle/Parcel
compatibility checks. Package, registered callbacks and exact-license checks passed.

The targeted qualification contains **193 distinct passed cases, zero failures
and zero skips**, assembled from recorded executions with equivalent production
inputs. Earlier failed runs remain documented. This is focused coverage, not a
full-suite or complete app/UI validation claim. New QA APKs remain uninstalled;
physical UI captures and live-provider sign-in are unfinished. No startup,
memory or complete visual-parity improvement is claimed.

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
