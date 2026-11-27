# C168 reader gutters and current Native UI

Frozen packaging producer `254b083d81cd8af2cc401b37c99b128bce39957a`, tree `2f7bd30d00b974173d8951ab4bcf3eb65d68e238`; Native UI `bd8190af9452c4af5b0540db31e9451b01b1c559` (1,262 verified inputs).

The observed C166 dark newsletter retained its authored navy paper and pale ink but had no left inset. Its source contains body paint and a color-scheme rule, without an authored margin, padding or structured layout. C168 recognizes this bounded simple-prose case separately from implicit text-color treatment. It preserves the original styles and adds the reader's logical gutters. The new structural check stops at the first non-prose element and after 512 nodes; unknown or structured cases keep their original layout.

The initial newsletter regression failed against the original implementation. The first candidate failed compilation because the nested `FilterResult` import was missing; no tests from that attempt are counted. The corrected candidate passed all 63 HTML tests (10 provider, 42 sanitizer, 11 cache; no errors or skips) and compiled the Android fixtures. Its before/after diff matched. Both failures remain in the evidence archive. Independent source and fixture reviews passed. These checks used the earlier UI pin; the final latest-pin packaging and runtime results must be recorded separately.

- Baseline: `/workspace/verification/final-local-email/c168-baseline.CHdh6QpF`
- Compile failure: `/workspace/verification/final-local-email/c168-candidate.Mak7j3pb`
- Corrected candidate: `/workspace/verification/final-local-email/c168-candidate-import.gROd0Zei`
- Latest library integrity: `/workspace/scratch/c168-ui-pin-bd8190af`

The 2× newsletter fixtures measure both left- and right-aligned ink against the same WebView crop and verify the authored palette. Both phrases must also be checked in the original screenshot. The compact reader fixture now expects the actual committed image policy: local CID images enabled while network loads remain blocked, with matching document identity and visible remote-image consent. The old C166 composite timeout remains a failed check; the correction alone does not prove which original operand failed or independently verify network enforcement.

## C166 physical evidence retained

The dark newsletter's inner JUnit, authored palette and owned-display cleanup passed. Its caller-after snapshot was unavailable, so the overall verdict remains unknown. The light attempt lost inner evidence after a caller-state difference and remains unqualified. The compact LTR attempt timed out before any screenshot and remains failed/unqualified. No screenshots or timings from these attempts qualify the new candidate.

- Dark PNG and original transcript: `/workspace/verification/c166/cm-reader-newsletter-dark`
- Light failure and read-only reconciliation: `/workspace/verification/c166/cm-reader-newsletter-light`
- Compact failure: `/workspace/verification/c166/cm-reader-compact-ltr`

An isolated sampled ART diagnostic completed with matching caller boundary, released display and no lingering QA ownership. Its exact trace is 222,032 bytes, SHA-256 `183aa858b59b34bca76bb5f630794f04050d9392bce85b8925056953c13b6423`. Independent byte, process, clock and stack checks found seven main-thread transition groups inside the profiled reader-inflation interval; five include `NativeXmlTextView` construction. Two include XML color-resource loading, one of those during account-badge construction. These samples do not assign elapsed cost to individual constructors, qualify warm-opening performance, or establish a speedup. The diagnostic used a prepared renderer and cannot be compared numerically with the earlier unsampled first-open measurement. The original validator's compact-ART-thread-ID mismatch is retained as a tooling failure, with the corrected independent identity checks documented.

- Original trace, metadata and process receipts: `/workspace/verification/c166/cm-reader-art`
- Stack analysis: `/workspace/verification/c166/cm-reader-art/inflate-stack-analysis.json`

One separate unsampled C166 ready-idle run passed its fixture and renderer-warmth checks but remains overall unqualified because the caller boundary changed. It released its owned display with no escapes or lingering activities, and QA ownership was absent afterward. First/reopen drawable bodies were 466/284/248 ms; headers were 227/149/140 ms. The spare's warm document dispatched 28 ms before the first tap. This fixture does not timestamp inbox arrival, and it observed the unchanged 0.5× system scales. The values describe a different warmup cohort and are not a controlled speedup claim. Original receipts are in `/workspace/verification/c166/cm-reader-ready-idle`.

## Delivery status

The latest-pin optimized build passed in 10m13s. The unsigned APK is 8,032,414 bytes, SHA-256 `1adae4b2ff960424cb25f75fdfad8120e9ddf4df5fb9ebf7c700e30ae9dec2db`. Exact-source static checks passed for package/version/manifest policy, alignment, unsigned state, flags, demo behavior inventory, worker and Glide retention, launcher identity, and dependency notices. Against the exact C167 baseline, APK size, resource table, compiled file resources and legal payloads are unchanged. The active OkHttp suffix data remains present and the unused Apache suffix payload remains absent. Eight mapping archives were verified before generated-output rotation.

- Artifact: `/workspace/verification/final-local-email/c168-optimized-delivery.bIyXUdDw/artifact.json`
- Static checks: `/workspace/verification/final-local-email/c168-delivery-static/verified.JTfGj8dD/result.json`
- Published main readback: `/workspace/verification/c168/source-publication.json`

C166 remains installed on CM with the original app identity and data. C167 was not uploaded, signed or installed: its upload returned HTTP 429 with a 28-minute retry period. The earliest conservative retry was 08:14 UTC on 2026-11-27. C168 supersedes that pending artifact. Builds stay in the cloud; DC is authorized only as transit through the cross-transfer skill.

After the cooldown, one ordinary upload of the exact C168 APK to DC succeeded. Independent DC and CM readbacks matched all 8,032,414 bytes and the SHA-256 above. The bounded cross-transfer listener and independent CM readback ended with closed empty drains. Original receipts: `/workspace/verification/c168/cm-dc-production-transfer.json`.

CM fast-forwarded its clean checkout to the exact producer and signed using the existing key. Independent signed readback verified 8,040,354 bytes, SHA-256 `e97dc26c32d0622df10c6cf33ba4b3f17aeb0d2b39c1ae1b5ee23d20d067bef9`, with the existing certificate and retained ZIP payload. The installed C166 APK, UID, data-container identities and grants remained unchanged, and sampled foreground state matched. There was no installation start or receipt. Signing keys stayed on CM. Receipt: `/workspace/verification/c168/cm-source-preflight-sign.json`.

The matching QA graph passed in 6m50s. Its first staging attempt ran out of space while creating the runner mapping archive directory; the compiled APKs were already present. That original failure remains recorded. After verified duplicate generated-output rotation, staging recovered without a rebuild or changed APK bytes. All 15 mapping archives were verified. Target: 13,576,828 bytes, SHA-256 `ffcf7de4a113e42680cab01a586d496863a8683110d90e066840378550ab892b`; runner: 9,057,428 bytes, SHA-256 `e9c5114eccf4bc998596057270e7bfd7c3c8655d0284067c625a97fafe64dc8f`. Both retain the existing QA certificate, lack INTERNET permission, and pass 16KiB alignment. Static evidence: `/workspace/verification/final-local-email/c168-reader-qa.ZZhAUJ35/qa-static.json`. This compiles the fixtures against the final UI pin; it does not qualify their physical execution.

Installation and rendered outcomes must be appended after they occur. Production readiness and private-provider validation remain unqualified.
