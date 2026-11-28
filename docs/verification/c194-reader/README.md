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

Release-style performance qualification, the newer shared UI pin, final personal
delivery and broader application qualification remain unfinished. There is no
speedup or production-readiness claim for this change.
