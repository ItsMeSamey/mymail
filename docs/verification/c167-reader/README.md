# C167 reader qualification

Frozen producer: `2e2a9b10cc183a76ad10d3a88b9ccdadb6e82a7c`; tree `08397b626a11c1cd28c14b4a54a6c133e6c5351d`; Native UI `a4d89634a442fb539c9e32014e4e28c49328783a`.

Unframed prose with narrowly recognized body-only zero-reset head stylesheets now receives the reader's logical gutters. Authored nonzero insets, structured layouts and ordinary non-reader processing remain unchanged. Pending headers avoid assigning unchanged subject and sender text while retaining fallback and visibility updates. No device latency improvement is claimed.

Both baseline regressions failed at their intended assertions, without infrastructure failures: one redundant text callback and a missing prose marker. The candidate passed all 89 checks without skips: 28 reader, 8 HTML-head, 42 sanitizer and 11 cache cases. Source diffs matched before and after each candidate run.

- [Baseline failures](/workspace/verification/final-local-email/c167-baseline.j54YaC8u)
- [Reader and HTML-head checks](/workspace/verification/final-local-email/c167-candidate.d6BQNzVk)
- [Sanitizer and cache checks](/workspace/verification/final-local-email/c167-cleaner-controls.f9MemkvU)

Independent reviews approved both production patches and the Android fixture pair. The additional fixtures use actual MIME extraction, opposing text alignments, light/dark themes at 2× text and an authored 3px inset control. The assertions distinguish gutters above/below 8dp of visible ink, not exact CSS pixels. The QA build and DEX readback below qualify compilation; physical execution of these new cases remains pending.

A fresh one-byte native CM upload failed with terminal `permission_denied`. Under the user's explicit fallback instruction, the cross-transfer skill moved the exact C166 production and QA APKs through DC. Every transfer finished with independent CM byte-count/SHA-256 checks and closed process receipts. DC was transit only; compilation stayed in the cloud. Transport recovered, but CM's native upload handler was not repaired.

- [One-byte failure](/workspace/verification/c167/native-one-byte-upload.json)
- [Production transfer](/workspace/verification/c166/cm-dc-production-transfer.json)
- [QA transfers](/workspace/verification/c166/cm-dc-qa-transfers.json)

C166 device evidence cannot qualify C167 changes. Signing, installation, rendering and timing outcomes must be added from original receipts. No provider credentials or account data were migrated and no real email was sent.

## C166 installed delivery

CM signed and installed the separately qualified C166 producer `1a3e81e3ae08575079b5d63296bb8aaaf18bb08e`. The signed artifact is 8,040,354 bytes, SHA-256 `c38e1100d33f6fee6ecc5776b74ec7845a36c714c7dcb8fa360c1b66feab0cfe`. Independent readback matched the installed bytes and preserved the certificate, package/version, app UID, first-install timestamp, CE/DE directory identities and permission fingerprint. Installation and independent readback had matching foreground observations. Foreground changed during the earlier sign-only phase; its cause is unestablished and no restoration was attempted. Every process ended with a closed empty drain. [Signing](/workspace/verification/c166/cm-source-preflight-sign.json) · [Installation and independent readback](/workspace/verification/c166/cm-personal-install.json)

## C167 packaging

Optimized delivery passed in 8m35s. Its unsigned APK is 8,032,414 bytes, SHA-256 `7f5153a9a14d156ffd35869b806388ea13d52290a0db3e2400bb70198d1c2bde`, equal in size to C166. Static checks passed, including byte-identical resources and legal payloads versus C166. The first audit attempt stopped at a stale C165 comparison hash; its failed receipt is retained separately. Independent review confirmed that the corrected scratch comparison changed only the baseline identity and retained all checks. [Artifact](/workspace/verification/final-local-email/c167-optimized-delivery.NWjxQY2z/artifact.json) · [Static verdict](/workspace/verification/final-local-email/c167-delivery-static/verified.HXGM5Vns/result.json)

The matching QA pair built in 5m03s. The target is 13,576,828 bytes, SHA-256 `e2a2e3a1de41cb9a644b6aa41ee36d8d72a39722432aa62ac1e1dbebe7948831`; instrumentation is 9,053,248 bytes, SHA-256 `428ea9091d7367996ac0fef7de561803dd944f89015d0061af62f6c7f88aa8da`. Package/signer/alignment/no-Internet checks passed. Actual runner DEX retains both gutter fixture IDs, JUnit selector, isolation and visual oracles. [QA static receipt](/workspace/verification/final-local-email/c167-reader-qa.AiuScQXx/qa-static.json) · [DEX readback](/workspace/verification/c167/qa-dex/gutter-fixture.json)

## Actual C166 reader measurements

One isolated physical fast-open run passed all test/fixture/owned-display checks and closed cleanly. First body frame submission was 938ms and verified drawable body 969ms; two same-renderer reopens submitted at 316/281ms and verified drawable at 337/300ms. Visible real headers appeared at 241/197/182ms. Provider startup began 35ms before the first click, so this does not establish a fully cold provider. Animation settings stayed at the observed 0.5×. The owned display released with zero escapes or lingering activities. Caller state matched at boundaries, not under continuous observation. These values establish remaining latency, not production readiness or a C167 speedup. [Original receipts](/workspace/verification/c166/cm-reader-fast-open/process-receipts.json) · [Phase deltas](/workspace/verification/c166/cm-reader-fast-open/phase-summary.json)

A subsequent light-newsletter attempt remains unqualified: caller state changed and the old wrapper failed before exporting inner test/cleanup/image evidence. A read-only reconciliation found no display with its exact nonce and no QA ownership; its in-run display ID/counters/image remain unknown. The run was not replayed. Revised reporting retains fixture evidence before the separate caller check without relaxing the overall verdict. [Original failure](/workspace/verification/c166/cm-reader-newsletter-light/process-receipts.json) · [Reconciliation](/workspace/verification/c166/cm-reader-newsletter-light/reconciliation.json)

## C167 transfer cooldown

The attachment service rejected the first C167 DC upload with HTTP 429 `upload_protection_limit_exceeded` and a 28-minute retry instruction, observed at 07:45:39 UTC on 2026-11-27. The DC destination was confirmed absent and no CM listener started. No C167 APK was transferred, signed or installed. The earliest conservative retry is 08:14 UTC through the same supported route; no chunking or alternate-host workaround was used. Independent C166 device work continues during the cooldown. [Exact rejection and reconciliation](/workspace/verification/c167/dc-exchange-rate-limit.json)
