# APK size evidence

The published 25.0 reference is 11,807,657 bytes. Its stored DEX payload is
5,444,892 bytes (46.11%); resources are 5,438,054 bytes (46.06%).
The resource table alone is 4,310,044 bytes. Native libraries contribute
238,332 bytes (2.02%), across four ABIs.

The exact artifact hash, entry sizes and ABI totals are recorded in
[apk-size-reference-25.0.json](apk-size-reference-25.0.json). That measurement
is historical evidence. The exact APK was reacquired from the official release
into `build/references/thunderbird-25.0.apk`; its size and SHA-256 match the
record. The analyzer reproduces all recorded categories, ABI totals, largest
entries and overhead exactly.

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

No optimized fork APK has been verified. Removing Compose, telemetry and unused
product modules changes reachable code; release shrinking must confirm actual
savings. Source-tree deletions and uncompressed dependency JAR sizes are not APK
savings. Do not discard supported locales, ABIs, licensing, or mail functionality
solely to improve this number. Runtime performance and visual parity require
separate measurements.

## Planned same-source release comparison

Build the untouched upstream base `2d881297d9005af4d8035d382f078d07aaa0e079`
from `build/reference-visual/repo` alongside the fork, using
`:app-thunderbird:assembleFossRelease -Pminify=true` and
`:app-email:assembleFossRelease -Pminify=true`. These tasks have not been run
for this comparison. Preserve the reference production UI and dependency graph;
only documented test harness and environment adaptations are allowed.

Use the same installed JDK 25, Gradle 9.7.0, AGP 9.5.1, SDK 37 and native resource
tools. The reference requires a temporary build-only override of its Java 21
daemon criteria; preserve and restore the original file. Keep separate writable
Gradle homes and outputs, reuse dependency caches read-only, and run centrally
after the active app build. No package installation or global configuration
change is needed for this planned attempt.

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
optimized reference/fork pair or release-size saving is established yet.
