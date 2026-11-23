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

Current source `0c48b9bc` adds reviewed AndroidTest capture corrections to the
`058929ec` search-focus and Back-test fixes. Compilation and the eight-case
toolbar rerun are pending. The latest completed build,
`54f10a7e`, produced all five APKs and passed full release lint with zero
errors, 4,088 warnings and two hints. Its 13 focused tests finished
11 passed/two failed; the affected eight toolbar cases await rerun.

The signed release candidate is **7,627,183 bytes** and optimized debug is
**13,148,056 bytes**. The personal app still runs `08e6098`, version
**0.1.0/code 4**, at 13,160,344 signed bytes.

Isolated MCP preview, Home and light/dark theme-selector captures passed and
received visual review. Settings and motion checks encountered capture-harness
failures and remain incomplete. The visual QA pair remains installed and was last observed stopped;
fresh device reconciliation is pending. Live Google completion, full UI parity and performance gains
are not established.

See [current fork status](docs/verification/current-fork-status.md) for evidence
and [settings changes](docs/verification/settings-simplification.md) for the
complete removal/relocation list.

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
