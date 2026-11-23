# Email

Email is the temporary name of this Android mail client fork. Its application ID is
`app.smallthings.email`.

Every build variant uses version `0.1.0` and internal version code `4`. Both stay
fixed until explicitly changed by the user; builds do not append version suffixes.
The code remains `4` so existing test installs can update without resetting data.

The UI is being ported to SmallThingz Native UI and Android Views. The fork retains
the mail engine, account storage, compatible settings import/export, and selected
OAuth/client identity profiles. Telemetry, donation/support surfaces and About
screens are removed.

## Build

On the connected Termux environment:

```sh
./scripts/build-termux.sh :app-email:assembleFossDebug
```

On an Android SDK development machine:

```sh
./gradlew :app-email:assembleFossDebug
```

The current module name remains `app-email` until the coordinated rename.
The Termux wrapper accepts explicit Gradle tasks and uses local ARM64 resource tools.

## Status and verification

The migration is in progress. A finished APK, reduced APK size, performance gains
and pixel parity have not yet been verified.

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
