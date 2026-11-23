# APK size evidence

The last measured optimized fork release artifact is **8,906,111 bytes** (8.91 MB decimal,
8.49 MiB), unsigned, with all four ABIs retained. Its SHA-256 is
`4259c59b2cf1ba27eea28ed8546ead07db9c83a155d828af56b81b3c5e64379e`.
The source/configuration fingerprint is
`b3d8bcb6271f94ff7952e73dc2c0a69eccfa2aff69ffbec16e324b9b1d524b8c`
(HEAD `dbba33a` plus the release-only DEX packaging change, subsequently
committed as `4454f156bd6b1487f84d00f176e3ef8422f14d7b`).

This is a historical artifact, not an APK built from the current integrated
source. See [current-fork-status.md](current-fork-status.md) for the source
snapshot and outstanding build, test and device checks.

| Artifact | APK bytes | Expanded DEX bytes | ZIP DEX payload bytes |
| --- | ---: | ---: | ---: |
| Earlier optimized fork, uncompressed DEX | 12,739,923 | 7,564,860 | 7,564,860 |
| Optimized fork, compressed DEX | 8,906,111 | 7,564,888 | 3,742,565 |
| Published 25.0 reference | 11,807,657 | 12,045,160 | 5,444,892 |

The measured fork APK is 3,833,812 bytes (30.09%) below the earlier fork artifact.
This reduction is primarily **ZIP compression of DEX**, not newly removed
bytecode: expanded DEX changed by only 28 bytes. Both measured DEX entries use ZIP
method 8, and their decompressed hashes exactly match the preserved R8/L8
outputs from the same build. Compression saves 3,822,323 bytes in those payloads;
the total APK delta also includes archive layout and small rebuilt-entry changes.
That artifact uses the supported release `useLegacyPackaging` setting.
Current source also enables this packaging for opted-in optimized debug builds.

The measured APK contains 4,537,120 resource bytes (50.94%), including a 4,055,068-byte
resource table; compressed DEX contributes 3,742,565 bytes (42.02%), and native
libraries 194,836 bytes (2.19%). Detailed measured entries, ABI totals, artifact
paths, hashes and comparison limits are in
[apk-size-fork-compressed.json](apk-size-fork-compressed.json).

The published 25.0 reference is 11,807,657 bytes. Its **compressed** DEX payload
is 5,444,892 bytes (46.11%); resources are 5,438,054 bytes (46.06%).
The resource table alone is 4,310,044 bytes. Native libraries contribute
238,332 bytes (2.02%), across four ABIs. The measured unsigned fork artifact is
2,901,546 bytes (24.57%) smaller, but the published reference has a different
source revision and signing layout. This is not an isolated measurement of
native UI replacement.

The exact reference artifact hash, entry sizes and ABI totals are recorded in
[apk-size-reference-25.0.json](apk-size-reference-25.0.json). The exact APK was
reacquired from the official release into `build/references/thunderbird-25.0.apk`;
its size and SHA-256 match the record. The analyzer reproduces all recorded
categories, ABI totals, largest entries and overhead exactly.

## Reproducible measurements

Run from the repository root:

```sh
python scripts/analyze-apk-size.py path/to/app.apk --label foss-release --output build/termux/apk-release-size.json --compare docs/verification/apk-size-reference-25.0.json
```

The analyzer measures compressed ZIP entry payloads, expanded bytes, category
and ABI totals, the fifteen largest entries, and ZIP/signing/alignment overhead.
The optional comparison reports byte deltas; it does not attribute their cause.

Use an optimized release APK for release-size claims. Record source revision,
build variant, signing, supported ABIs and languages for each artifact.
The published 25.0 reference differs from this fork's upstream main base, so
their delta alone cannot establish the effect of the native UI migration.

## Current limitations

The compressed APK predates the subsequent changelog pruning, signature-parser
consolidation and release feature-storage cleanup. Their source changes have
been applied, but their additional APK savings are **not measured yet**. The
same applies to the subsequently applied native UI, settings, privacy, motion,
resource and obsolete-code changes. Source-tree
deletions, method-code attribution and uncompressed dependency JAR sizes are
not APK savings.

DEX compression reduces the distributable archive; Android may extract code
instead of directly mapping uncompressed entries. These measurements establish
neither installed-space savings nor faster startup, lower memory use or visual
parity. Those need separate checks. Supported locales, ABIs, licensing and mail
functionality have not been removed for this packaging change.

## Planned same-source release comparison

Build the untouched upstream base `2d881297d9005af4d8035d382f078d07aaa0e079`
from `build/reference-visual/repo` alongside the fork, using
`:app-thunderbird:assembleFossRelease -Pminify=true` and
`:app-email:assembleFossRelease -Pminify=true`. These tasks have not been run
for this comparison. Preserve the reference production UI and dependency graph;
only documented test harness and environment adaptations are allowed.

Run builds on RD with the supported task-local JDK 21 and Android SDK at
`/home/a/.android/sdk`, following `AGENTS.md`. Match and record the resolved
Gradle, AGP, SDK and resource tools for both sides; the previous Termux/JDK 25
workaround is not the current workflow. Keep separate writable Gradle homes and
outputs, reuse dependency caches read-only, and serialize this comparison through
the build owner after the active app build. Keep source edits and signing keys
on CM; do not run Gradle builds there.

The reference specifies version 27.0/code 4; the fork is pinned to version
0.1.0/code 4. Record this small metadata difference in the comparison. Both
retain identical 53 locale filters, resource shrinking and R8 enabled for
release, and no app/convention ABI filter.
Keep all locales/ABIs; do not inject device-only ABI, density or language flags.
Both release signing-property files are absent at inspection, and the signing
helper permits an unsigned output. Compare unsigned APKs on both sides and
verify their actual signing, language and ABI inventories before calculating
deltas. Harness debug hosts and androidTest dependencies must not enter release.

Analyze the reference unsigned APK with the existing
`scripts/analyze-apk-size.py`, then analyze the fork unsigned APK using
`--compare` against that reference JSON. Record APK hashes, source fingerprints,
exact build flags, compressed DEX/resources/native payloads, and archive
overhead. Keep the published 25.0 report as separate historical evidence.

This comparison measures the **whole fork's** change from the same source base,
including branding, requested feature removals, dependency cleanup and native UI
work. It cannot attribute the entire delta to replacing Compose alone. No
optimized same-source reference/fork pair has been established yet; the measured
packaging reduction above is separate from that comparison.
