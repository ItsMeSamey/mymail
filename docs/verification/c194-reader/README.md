# Reader layout during a pending page commit

The C193 ordinary-touch measurement passed its document/frame checks but did not
improve latency. Release-to-submitted-frame times were 791.69, 832.02 and 407.53 ms,
compared with C192's 728.74, 384.48 and 383.28 ms. Both used debuggable visual QA
with unchanged 0.5× animation settings. These are not delivery-build measurements.

In both repeated C193 opens, the exact pressed document was already loading, but
its commit arrived after the selected header and first layout. The previous
early-layout admission required that commit, so it missed both opportunities.
This does not explain the full regression: the slower repeat had already accrued
additional delay before authoritative body binding.

The change permits an eligible, already-submitted plain-text document to move
invisibly into the selected reader's final layout. The geometry observation is
bound to that exact document and WebView client. Showing the body still requires
the matching commit, current source/configuration/owner, unchanged geometry and a
fresh selected visual fence. A missing commit at authoritative binding immediately
falls back to loading the authoritative document; it does not wait for speculation.

## Host evidence

The exact base is `6b7d4da042fd8d06d05c5be5d1235d194a620856`, using shared UI
`be8d5500be7fb908c3ce8ad9514d981829198b45`.

- Original baseline `c194-inflight-host-baseline.1kwsgf40` reproduced the expected
  assertion that the submitted press must be laid out before its Chromium commit.
  Gradle exited 1; the expected-failure qualifier passed. Summary SHA-256:
  `13496bd65bec59cbf25f232a3d4e117feeafc97b8f0b6fd0f057717577e14710`.
- Original candidate `c194-inflight-host-candidate.krrfg_5j` passed all ten cases
  across `ReaderDelayedLoadingTest` and `PressedPlainNavigationTest`. They cover
  commits before/after layout, missing/wrong/late commits, retirement, replacement
  navigation/parts, changed generations and selected geometry/configuration.
  Summary SHA-256:
  `bd37948688a36d6ab3a89129b4f0a2debfeb52b7c246d3f7c0437cea1c5d52ee`.
- The tested candidate's effective tree was
  `c298d9c2b40ddcf02a437aae632c375734f7dbc9`. This documentation was added afterward.
  Both runs preserved the original OOM counters. Two independent source reviews
  preceded the runs. Host tests model Chromium callbacks and native geometry;
  physical admission and benefit remain unverified.

Original runs and their XML/source/command/capacity receipts remain under
`/workspace/verification/final-local-email/`. The three previous timing
classifications also remain unchanged by the separately prepared future validator.

## Shared UI update

Commit `6d978bf8fec619b4d95835c3521fb7004af969b8` updates the library to
`af4653f92a43da7e4323e1546008f2927d9312ea`. Its actual debug and release Kotlin
compilation completed. Nineteen distinct tests passed on this source: the ten
reader controls above, five Email toolbar/search controls, and four upstream
glyph-cache/permission-row controls. An independent review verified the original
XML, source fingerprints and unchanged OOM counters.

The original `c194-af465-host-candidate.682apds1` remains unqualified: ten reader
tests passed, but missing SDK 28 prevented the toolbar/search classes from
initializing, and the native runtime's offline cache record prevented the upstream
tests from starting. Restoring the declared SDKs and resolving the unchanged
runtime through the configured repository corrected those setup failures.

- Five Email tests passed in `c194-af465-missing-toolbar.r7pylp4q`.
- Four upstream tests passed in `c194-af465-missing-native.npy2n46f`.
- The combined nineteen-test receipt is
  `/workspace/verification/c194/af465-combined.json`, SHA-256
  `819919d7bd3b9b1d9f66facd6767553f7fa86b3d8fcb8f486e948e7580d05e35`.

The intervening native setup failure and later pre-dispatch memory admission
failure remain preserved. They are not successful test runs. No dependency
versions or resource floors were changed to obtain the passing results.

## Separate release-style reader benchmark

The opt-in `releaseReaderCohort` build uses `benchmarkDelivery`, release library
variants and delivery's bundled feature-flag configuration. It excludes the
visual debug override provider. Its two fixed package pairs are
`app.smallthings.email.visual.perf.c194baseline` and
`app.smallthings.email.visual.perf.c194candidate`, each with its own `.tests`
runner. They retain the isolated offline manifest and existing QA signer. Normal
visual and delivery builds keep their original admission paths.

The dedicated runner accepts only the owned-store control and ordinary touch
measurements for the existing local plain-text and HTML fixtures. Both require
the expected fixture identity and unchanged account, permission, display and
caller checks. The release cohort does not admit ART sampling. Before Home, it
checks the eight effective delivery flags and absence of the debug override
provider; this is outside the touch interval and cannot establish cold production
launch latency.

The baseline and candidate will differ only in the three reader production files
changed for pending-commit layout. Their harness and UI source must match. Source
review and fixture admission checks are complete; compilation, emitted optimized
linkage, signed pair validation and physical measurements remain pending. The
existing debug-cohort times cannot serve as the release-style baseline.

## Existing physical evidence and limits

C193 light LTR and dark RTL 2× footer cases passed, with independently reviewed
header, held-swipe and settled images. Their endpoint geometry stayed consistent.
The separate dark 2× synthetic white-paper case passed with 36/37 px side gutters,
matching native texture, retained authored accent and no horizontal overflow.
These images belong to C193, not this new candidate. They do not establish
continuous swipe smoothness or mixed-direction text behavior.

The original C193 corner case remains UNKNOWN because its caller-state observation
was incomplete. A later clear observation does not change that result. All native
cases finished and their original artifact downloads were hash/size verified.
The personal C182 installation and accounts remain untouched.

Release-style performance qualification, physical qualification with the newer
shared UI, final personal delivery and broader application qualification remain
unfinished. There is no speedup or production-readiness claim for this change.
