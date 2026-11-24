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

The built application revision is `b41b3dbd`; subsequent changes are limited to
dependency baselines and documentation. All five APK assemblies passed across
the QA/main phases, and full release lint finished with zero errors, 4,087
warnings and two hints. Version remains **0.1.0/code 4**.

The signed release is **7,619,047 bytes** (7.62 MB); optimized debug is
**13,144,044 bytes** (13.14 MB). The debug update is installed on CM with the
same package, signer and UID, without clearing data. Its exact signed APK passed
the existing Java/nested-Bundle compatibility proof. All eight QA packages
were removed.

The final Interaction capture passed and root/council accepted its two native
dropdown rows. Earlier main Settings, Display, Google, Home and mailbox captures
retain their original revision labels. These are bounded static checks;
complete UI/animation coverage and live Google completion remain unverified.
Play Services authorization requires a verified Google registration matching
this app's package and signing certificate; browser OAuth remains available.

See [current fork status](docs/verification/current-fork-status.md) and the
[complete settings-removal ledger](docs/verification/settings-simplification.md).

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
