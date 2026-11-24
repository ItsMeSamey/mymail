# APK size evidence

## Built and signed application: b41b3dbd

Version remains **0.1.0/code 4**. Subsequent dependency-baseline/documentation
commits do not change the built application.

| Variant | Unsigned bytes | Signed bytes | Signed SHA-256 |
| --- | ---: | ---: | --- |
| Optimized release | 7,612,467 | 7,619,047 | `b873bf7e9f25d76769017bfdc0bd9c4c42038d5aa5920fe833b6369c87cc9e9a` |
| Optimized debug, installed | 13,585,296 | 13,144,044 | `5d39ab3ffede1b8ad1c85a9884c1d868edd0ef13eaa46e0852a33f2eb6b6176f` |

Both were signed on CM with the existing certificate; every ZIP entry payload
remained unchanged. Signing/alignment removes unreferenced archive gaps, so
the unsigned-to-signed debug difference is not removed code. All four ABIs,
supported locales and exact required legal assets remain.

| Compressed signed-release contributor | Bytes | APK share |
| --- | ---: | ---: |
| Resources | 3,685,698 | 48.37% |
| DEX | 3,451,814 | 45.31% |
| Native libraries | 194,836 | 2.56% |
| Assets | 75,085 | 0.99% |

Resources and DEX account for 93.68% of the signed release. Relative to the
same-variant `54f10a7e` candidates below, signed release is 8,136 bytes smaller
and signed debug 4,012 bytes smaller. No per-change APK delta isolates those
savings, and no speed or installed-space improvement is inferred.

Debug contains 8,501,229 compressed DEX bytes and 3,932,909 resource bytes.
Its 5,524,997-byte gap from release is 91.39% explained by the 5,049,415 additional
compressed DEX bytes. Both variants retain the same 194,836 native-library bytes.
A deeper name/debug-metadata analysis exists for historical `54f10a7e`; it is
not presented as a fresh breakdown of this artifact.

All five assemblies passed across QA/main phases. Full release lint passed
with zero errors, 4,087 warnings and two hints. The fresh release dependency
inventory and packaged DEX/original mapping checks exclude the checked Compose,
Glance, Google Material and NavigationUI families. The release inventory is
160 external/109 project artifacts; no fresh debug dependency inventory is claimed.
Twenty required legal assets are exact and five retired notices are absent.

The exact signed debug passed the existing Java/nested-Bundle compatibility
proof and is installed without clearing user data. QA sizes are unminified test
artifacts, not release-size measurements. Source-line/resource deletions are
also not APK measurements.

Current receipts:
`build/termux/evidence/rd-qualification-b41b3db-main/signing-index.json`;
`signed-size-summary.json` (SHA-256 `3f4db93f2327ebd232a7fdd5e19d80a07e56fa21283a50303c5cb7421141aaff`);
`extracted/completed-receipt.json`; and `installed-receipt.json`.
A controlled same-source optimized upstream/fork comparison remains unavailable.

## Historical candidate: 54f10a7e

The optimized release is **7,620,475 bytes unsigned**, **7,627,183 bytes signed**.
Signed optimized debug is **13,148,056 bytes**. Version remains **0.1.0/code 4**.
These candidates were signed on CM with the existing certificate and unchanged
ZIP payloads; neither was installed over the personal app. These are historical
measurements and do not describe the current source.

| Compressed release contributor | Bytes | Unsigned APK share |
| --- | ---: | ---: |
| Resources | 3,693,795 | 48.47% |
| DEX | 3,451,907 | 45.30% |
| Native libraries | 194,836 | 2.56% |
| Assets | 75,082 | 0.99% |

Resources and DEX remain the main contributors. All four ABIs, existing locales
and required legal assets remain. Signed release/debug totals equal the DBF
candidates below, while release payloads grew by 264 bytes (DEX 263; other
entries one). Archive layout balances that growth; equal totals are not a new
code-size reduction.

All five assemblies and full release lint passed; the focused test batch
finished 11 passed/two failed. The affected search-focus and toolbar cases subsequently passed at
`3705e1b8`; these measured APKs retain their original revision. Artifact existence is not complete product qualification.
Exact build/signing/size evidence is in
`build/termux/evidence/rd-qualification-54f10a7/`, particularly
`signing-index.json`, `extracted/completed-receipt.json` and
`extracted/audit/size.json`. Live-provider, full UI and performance claims
remain outside these measurements.

## Previous candidate: dbf749c5

The optimized release is **7,620,475 bytes unsigned**, **7,627,183 bytes signed**
(7.63 MB decimal). The optimized debug is **13,584,380 bytes unsigned** and
**13,148,056 bytes signed**. All are actual `dbf749c5` artifacts, version
**0.1.0/code 4**, signed on CM with the existing certificate. They are not
installed in the personal app. The completed successor is recorded above.

| Compressed release contributor | Bytes | Unsigned APK share |
| --- | ---: | ---: |
| Resources | 3,693,795 | 48.47% |
| DEX | 3,451,644 | 45.29% |
| Native libraries | 194,836 | 2.56% |
| Assets | 75,082 | 0.99% |

Resources and DEX account for nearly 94% of the unsigned APK.
`resources.arsc` alone is 3,380,400 bytes; `classes.dex` contributes
3,448,406 compressed bytes. Existing locales and all four ABIs remain.

Against the same-variant `2ddff45` unsigned release, the total falls by
16,384 bytes, while compressed entry payloads fall by only 1,295 bytes
(DEX: 1,298 fewer; other entries: one fewer; assets: four more).
Most of the total change is ZIP metadata/alignment, not removed code.
DBF's unsigned debug has 455,348 bytes of unreferenced ZIP gaps;
normal alignment/signing removes those gaps without changing entry payloads.
Its compressed DEX is 4,373 bytes smaller than the prior candidate.
Neither normalization nor source-line deletion measures faster startup or
lower memory use.

All five APK assemblies and full release lint passed at DBF, but its focused
test batch finished 17 passed/two failed. The popup assertions passed in the successor; its separate remaining failures
are recorded above. Artifact existence is not complete qualification.
The release audit retains 20 required legal assets, excludes five retired notices,
and finds none of the checked Compose, Material, Glance or NavigationUI families
in DEX/original mapping. A fresh release dependency inventory supports that
audit; no fresh debug inventory is claimed.

Exact artifacts and receipts:
`build/termux/evidence/rd-qualification-dbf749c/signing-index.json`,
`extracted/audit/size.json`, `extracted/audit/zip-size-comparison.json` and
`extracted/audit/final-qualification.json`.
A same-source optimized upstream/fork comparison remains unavailable.

## Recorded release: bf2c77b

The optimized unsigned release is **7,654,895 bytes** (7.65 MB decimal,
7.30 MiB), SHA-256
`63597e2e5331e6b58e23b7a48661adc3f01513bde86e210f31f4a307a00d0830`.
The signed APK is **7,664,047 bytes**, SHA-256
`aa4d1fa9431bf122c248db0a123c0b1e9846f90646a7ffec017a9a669b6eeb31`.
Source: `bf2c77bca2e0d1b5764d167477920b64526a3c02`; version 0.1.0/code 4.

| Compressed APK contributor | Bytes | APK share |
| --- | ---: | ---: |
| Resources | 3,711,821 | 48.49% |
| DEX | 3,455,581 | 45.14% |
| Native libraries | 194,836 | 2.55% |
| Assets | 75,093 | 0.98% |

Resources and DEX dominate. Resource pruning and code/dependency removal are
the useful areas for further analysis; reductions need resource reachability,
locale/ABI requirements and behavior checks. All four ABIs and existing locales
remain in this artifact. Broad locale removal or functionality deletion is not
counted as an optimization already performed.

[Exact unsigned report](apk-size-fork-bf2c77b.json) is copied byte-for-byte from
the artifact audit. Package/version, exact callback registrations, required legal
texts and the checked Compose/Glance/Material/NavigationUI graph, DEX and original
mapping exclusions passed. Release assembly/`lintVital` and 193 distinct targeted cases
are qualified; this does not establish complete UI or live-provider behavior.
The signed release passed its own old-producer Java/nested-Bundle proof.

Both unsigned and signed release totals equal the earlier `27633fb` release.
The new release has 2,224 more stored payload bytes, balanced by lower ZIP
overhead, with no orphan gaps. Equal totals are not a new size-reduction result.
The older unsigned report remains in its original artifact evidence directory;
its hash and source must not be overwritten with current results.

## Previously installed debug: 08e6098

The signed optimized debug is **13,160,344 bytes**, SHA-256
`cf121333939b85c34d8ff52978a43391a6966595ff408c5e0264584797735fdd`.
It was **12,288 bytes smaller** than the preceding signed `b174a3c` debug.
The original unsigned APK is 13,592,672 bytes, SHA-256
`a6fbec34ed963b7e7a33db28298faa770b77afc7e22f2d5934fd6045d017e778`.
It contains 455,132 bytes of unreferenced ZIP gaps. Actual packaged payload
fell by 16,022 bytes (resources 13,770; DEX 2,251; other 1). Standard alignment
and signing determine the delivered size; this is not a 432 KB code saving.
All four ABIs, locales, legal assets and the existing signer remain.
See [the latest increment](latest-increment.md) for actual installation and
verification limits. Later full-lint and artifact results are recorded above; keep these older
measurements tied to their actual revision.

## Historical debug and signing comparison

The preceding signed optimized **debug** is from `b174a3c`: **13,172,632 bytes**,
SHA-256 `f142f59c9723cc814fc161957c73c2379adf3745935195d1f9311acb2db83796`.
It is 4,096 bytes larger than the preceding signed debug. An approximately
3.92 MB orphan ZIP gap in its unsigned intermediate disappeared during standard
CM zipalign; every ZIP entry payload remained unchanged. That normalization is
not a source reduction or performance improvement. The actual signed debug
passed its old-producer Java/nested-Bundle proof.

| Artifact | Signed bytes |
| --- | ---: |
| Earlier release `27633fb` | 7,664,047 |
| Recorded release `bf2c77b` | 7,664,047 |
| Earlier debug `27633fb` | 13,168,536 |
| Earlier debug `b174a3c` | 13,172,632 |

Different variants are not a controlled size comparison. Source equivalence
through the later unit-fixture commits is recorded, but APK names remain bound
to their actual builds. Signing receipts are preserved with each artifact.

## Earlier DEX packaging measurement

The historical optimized fork release artifact is **8,906,111 bytes** (8.91 MB decimal,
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

## Limits of the historical comparison

The earlier compressed APK predates subsequent changelog, signature-parser,
feature-storage, native UI, settings and resource cleanup. The current candidate
above includes those integrated changes, but no per-change APK delta isolates
their individual effects. Source-tree deletions, method-code attribution and
uncompressed dependency JAR sizes are not APK savings.

DEX compression reduces the distributable archive; Android may extract code
instead of directly mapping uncompressed entries. These measurements establish
neither installed-space savings nor faster startup, lower memory use or visual
parity. Those need separate checks. Supported locales, ABIs, licensing and mail
functionality have not been removed for this packaging change.

## Planned same-source release comparison

Build the untouched upstream base `2d881297d9005af4d8035d382f078d07aaa0e079`
from `build/reference-visual/repo` alongside the fork, using
`:app-thunderbird:assembleFossRelease -Pminify=true` and
`:app-email:assembleFossRelease -Pminify=true`. The current fork release is
available. Only the original 27 visual fixture tasks
`:app-thunderbird:assembleFossVisual` and
`:app-thunderbird:assembleFossVisualAndroidTest` remain held. The
optimized reference release comparison is future work; its release task is
neither queued nor built. Preserve the reference production UI and dependency graph;
only documented test harness and environment adaptations are allowed.

Run builds on RD with the supported task-local JDK 21 and Android SDK at
`/home/a/.android/sdk`, following `AGENTS.md`. Match and record the resolved
Gradle, AGP, SDK and resource tools for both sides; the previous Termux/JDK 25
workaround is not the current workflow. Reuse the existing isolated dependency/Gradle cache serially, with separate
reference project, runtime and output directories. Coordinate each run through
the build owner; do not copy or delete caches or change global configuration. Keep source edits and signing keys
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
