# C172 multipart reader preparation and swipe fallback

Packaging producer `12411f92abab62a9ccacdea4c1a132787d306778`, tree `7ea9092f943e1339a12fd3a2e20efca2d068e5c3`, builds on `6b9fc2b4307a77ae657309e1ba55d2377485522f` and retains Native UI `dafb466e06e0789833b977edc080c68cc38a623e`.

The reader can prepare HTML from a fully downloaded, attachment-free `multipart/alternative` message with exactly two directly stored parts, plain text followed by HTML. The store checks row and MIME identities before copying bytes. Combined encoded and decoded bodies each have a 128 KiB limit, and combined headers have a 32 KiB limit. The prepared HTML follows the existing sanitizer and cache path. Passive renderer admission remains limited to the existing supported single-part messages. Ordinary selected loading still owns plain-text fallback, contact lookup, image network policy, encryption and attachments.

During a swipe, a rejected passive renderer can fall back to bounded local HTML preparation for the current target. The pager tracks the message reference, database row and cache generation. Repeated callbacks reuse current work, and a canceled gesture retires only the work it owns. The selected reader retains control of loading and display.

## Host evidence and review

- The multipart baseline ran two tests. The real-store case reproduced the missing preparation as a null advisory result. The encrypted-sibling control passed. The original failure is retained. `/workspace/verification/final-local-email/c172-alternative-baseline.rb4klvud`
- The multipart candidate passed 26 tests in 90.7 seconds, with zero failures, errors or skips. The input files matched before and after. Tests cover real-store lookup, matching sanitized output and cache hits, unchanged selected plain-text behavior, replacement of stale body bytes, size limits and encrypted-sibling exclusion. `/workspace/verification/final-local-email/c172-alternative-candidate.d9q4qmb4`
- The first swipe review found that the fallback was scoped to a message reference without the database row and cache generation, and gesture retirement could leave it running. The second review found that a passive renderer attempt still discarded useful work for the same source. The v3 source preserves same-source work and checks ownership before starting or publishing a fallback. Independent startup review approved v3 source. The earlier review versions are retained. `/workspace/scratch/c172-swipe-fallback`
- The combined pager and reader candidate passed 57 tests in 154.2 seconds, with zero failures, errors or skips and stable input files. It covers same-source preparation through passive priority, cancellation, subsequent admission, database-row and generation replacement, selected loading and header geometry. `/workspace/verification/final-local-email/c172-swipe-candidate.fmirz39n`

These results cover the recorded host cases and source review. Physical rendering, open and swipe latency, and frame continuity remain unverified.

## Packaging and device status

The optimized C172 build passed in 8m30s. The exact unsigned `app.smallthings.email.debug` APK is version `0.1.0` (code `4`), 8,048,882 bytes, with SHA-256 `d27be65d084f2e592f56427df69eac41be42afbc617d741399f9067ec0e836fc`. Exact static checks passed. `/workspace/verification/final-local-email/c172-optimized-delivery.kd2pMkQC/artifact.json` and `/workspace/verification/final-local-email/c172-delivery-static.RrPrEwCH/verified.UYtSaz9w/result.json`

The native whole-file upload reached DC at `/tmp/email-c172-exact-d27be65d.apk`. Independent DC readback matched the expected hash and exited zero in receipt `chunk-127022`. The most recent isolated QA APKs remain the C171 pair. `/workspace/verification/c172/native-production-transfer.json` and [C171 QA artifacts](../c171-reader/README.md)

The C172 read-only CM source preflight never started. Two admission attempts were rejected for request-scope validation, and the attempt after those corrections was refused because the phone was at process capacity. The earlier private-Termux upload denial is retained. A subsequent native Android upload to `/storage/emulated/0/Download/Email-c172-d27be65d.apk` completed with the exact C172 size and SHA-256; `/workspace/verification/c172/cm-shared-upload.json`. This transfers the unsigned artifact; it does not sign or install it. C166 remains the last verified personal CM installation, and the older C168 submission remains unresolved. C172 signing, installation and physical QA are pending. `/workspace/verification/c172/cm-source-admission.json`
