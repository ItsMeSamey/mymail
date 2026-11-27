# C171 pending image-consent geometry

Published packaging producer `6b9fc2b4307a77ae657309e1ba55d2377485522f`, tree `a214ac13dfeea8e7abb1fa122f0f1a53b81862da`, pins Native UI `dafb466e06e0789833b977edc080c68cc38a623e`. The public main readback matched the producer. `/workspace/verification/c171/source-publication.json`

The C170 baseline moved the reader body down by 52 pixels when a blocked external-image action appeared after message selection. The baseline host witness drove the real selected-header and selected-body callbacks and measured both the header growth and body displacement against the actual 52-pixel consent row. Its passing test reproduces the defect; it is not an acceptance result. Evidence: `/workspace/verification/final-local-email/c171-consent-baseline._582qx_t`.

The candidate uses the already bounded, sanitized local document to prepare an inert consent row for eligible adjacent messages. It validates message reference, database row, MIME part, cache generation, HTML settings and account image policy. Both blocked-image policies reserve the same geometry. Contact lookup, network policy and active controls remain owned by the selected reader. Known account and crypto metadata also bind in the pending header.

Independent review found that the selected-header callback would immediately hide the prepared row while the body decoded. The final change explicitly retains only a validated inert row through that boundary. A changed part or image policy retires it; normal failure, retry and authoritative body binding retain their existing behavior.

The candidate passed 149 host tests with zero failures, errors or skips, plus Android visual-fixture compilation, in 3m30s. The recorded source inputs matched before and after the run. Tests cover cache/sanitizer behavior, MIME extraction, policy invalidation, selected loading and recovery, contact lookup ownership, and unchanged body position through the intermediate loading state. Ten rendered header PNGs and four geometry reports were retained. All ten PNGs are byte-identical to the qualified C170 header frames; light and dark large-text frames were also visually reviewed. Evidence: `/workspace/verification/final-local-email/c171-consent-candidate.sl6mzuk3`, `/workspace/verification/c171/host-summary.json`, and `/workspace/verification/c171/retained-header-frames.json`.

The compiled external-image fixture distinguishes the original shift from prepared geometry and awaits a phone run. The host tests seed the prepared state. Device discovery timing, frame continuity and WebView rendering speed remain unverified. Partial, oversized, multipart, encrypted and attachment-bearing messages remain outside this narrow preparation path.

## Cloud packaging and host transfer

The optimized `fossDelivery` graph passed in 7m37s. Exact static checks passed for the unsigned `app.smallthings.email.debug` APK, version `0.1.0` (code `4`). It matches the C170 APK size and has a different SHA-256. `/workspace/verification/final-local-email/c171-optimized-delivery.sVe3t82l/artifact.json` and `/workspace/verification/final-local-email/c171-delivery-static.piGGkIAx/verified.vX9rJYgp/result.json`

The isolated QA graph passed in 3m40s from the same clean producer and input fingerprint. The first post-build staging attempt ran out of disk space while archiving mappings. Recovery reused the two already staged APKs without rebuilding or changing their bytes. All 15 mapping archive hashes matched the decoded bytes. Both APKs pass 16 KiB alignment, retain the same QA certificate and lack INTERNET permission. `/workspace/verification/c171/qa-staging-map-recovery.json` and `/workspace/verification/final-local-email/c171-reader-qa.y1PGOzVJ/qa-static.json`

| APK | Bytes | SHA-256 |
| --- | ---: | --- |
| Optimized unsigned delivery | 8,048,882 | `cca96e9ff26d7b024a6757fe13b883ea19e325d338c91c1b00809bc1dbb450e1` |
| QA target `app.smallthings.email.visual.c162` | 13,609,662 | `70876b23a04ebc5916dd84032d95a509f29615362f52dbc01197f66a9e5cf79c` |
| QA runner `app.smallthings.email.visual.c162.tests` | 9,086,190 | `8dcfc7611e1ee52616989f10dc4f089486bafbe97a0370f08c895d122ee59992` |

The native whole-file transfer delivered all three APKs to DC. Independent SHA-256 checks matched the cloud artifacts at `/tmp/email-c171-exact-cca96e9f.apk`, `/tmp/email-c171-qa-70876b23.apk` and `/tmp/email-c171-qa-test-8dcfc761.apk`. The DC hash command exited zero. Receipt `chunk-126510`.

## Device preparation

All C170 APKs reached DC through native whole-file upload, with independent matching hashes. The checksum receipt and read-only device receipts used the native download tool. No inline encodings or reconstructed chunks were used.

RD custody messages 38393–38396 cover one completed read-only observation: the original command exited zero, caller/serial/user and both package snapshots matched at the observed boundaries, and the exact claim was released. The installed isolated QA pair matches archived C162 bytes and independently verified signing certificates. Target version code is 4; the runner omits a manifest version code, which PackageManager reports as 0. The original offline verifier could not produce a receipt because its SDK-output and runner-version assumptions differ; those limitations remain recorded rather than presented as a pass. No QA update or instrumentation ran in that turn. Evidence: `/workspace/verification/c170/rd-readonly-summary.json` and `/workspace/verification/c170/rd-installed-archives.JbLqQnkv`.

CM remains at the last verified personal C166 installation. Its native upload was denied, and ordinary process starts were refused before acceptance because process capacity was exhausted. No capacity recovery was reported through CM topic message 2347. C168's earlier unknown submission remains unresolved and was not replayed. Signing, final installation, physical speed and private-provider qualification remain unfinished.
