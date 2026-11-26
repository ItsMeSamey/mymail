# C162 reader and graphics lifecycle candidate

The candidate is Email `2047e5f9fcc2d4515ce7d078c2204b0910220dfb`, tree `632a3f8725a215012ccb3ba420ec71002eef37a7`, with shared UI `2157cd709499b520e933ae250aa97134bf93300f`. The published source and independently verified personal CM installation remain at `5337d0e`. The candidate has passed cloud packaging and static audit. Publication, transfer, signing, installation and candidate physical QA remain pending. [Installed delivery record](../c162-reader-settings-mcp/README.md)

The candidate defers reader participant-pane constraints and keeps retained presentation state across visible updates. It includes the shared native graphics lifecycle changes and revised isolated folder and attachment fixtures. The UI pin matched all 1,224 cached input hashes. Fourteen procedural-noise host cases passed at `2047e5f`. At the earlier exact reader fix `4183146`, three selected participant layout cases passed and the reader infrastructure recovery passed all 25 reader cases. The two baseline participant failures and the original native-runtime and storage failures remain retained.

The later test-only source `ce37913a6a8696b179350e23c592cc84f32b1e50` passed three selected host cases with no failures, errors or skips. Two graphics cases verify icon and layered-mark reconstruction after hiding; one retained-export case verifies light grain, opaque black and restored light grain. Both root and the independent UI reviewer inspected all five original 64-pixel PNGs and verified that both before/reveal pairs match pixel for pixel. The retint frame preserves the icon while changing its direction and color. The layered mark preserves its circular black plate, transparent corners and separate colored strokes. These are SDK 28 Robolectric native software renders and cache-reference assertions, not physical compositor, launcher, process-recreation or resume-latency measurements. The export backdrop case has pixel assertions but no captured PNG. Exact XML, checksums and frames remain in `verification/c162/ui2157-graphics-host/`; the completed lane is `verification/final-local-email/c162-ui2157-graphics-native.uuuUYSaf/`.

## Sealed cloud artifacts

| Artifact | Bytes | SHA-256 |
| --- | ---: | --- |
| Unsigned optimized delivery APK | 8,073,033 | `c9f03dbb83a4fc0ce6e7977ba5660f7068669994522a0e41db405dd9f8127695` |
| Signed isolated QA target APK | 13,461,049 | `4220d4757081bec3a5ea41280d064807d869acdac0b5d1e9e646f0050b79a1ee` |
| Signed QA companion APK | 9,009,777 | `ad504e7fca3e6354d220a55f5cd68143e6d413dafafad785d05edb7e3bcfcc63` |
| Candidate source bundle | — | `8e3e3148e937ee2e04630b3bddc2078dd98da5358e12c3f3ac642cecee59c029` |

The exact delivery build completed in 8m 25s. The unsigned APK passed alignment, package and version, manifest and eight referenced XML resources, flag catalog, 28 offline mailbox entries, launcher assets and dependency notices checks. Its main DEX release R8 marker matches the archived mapping. The original names of all four persisted workers and the public MCP worker constructor remain present. All eight compressed delivery mapping inputs verify against their archived hashes. These are static checks.

The isolated QA pair completed in 7m 57s. Both use the existing QA signer, aligned archives and a dedicated instrumentation target. The visual target is debuggable and has no Internet permission, personal OAuth callback or MCP provider registration. Its saved host and package checks establish neither physical fixture recovery nor optimized runtime performance.

## Pending transfer and publication

The existing CM upload path returned `permission_denied` after the transfer context was refreshed. Normal Termux metadata confirmed the destination parent was writable and the new target files were absent; the service rejection therefore does not establish a filesystem-permission cause. A fresh context at the destination parent also returned the same completed rejection. All these jobs have final receipts; no candidate test or install operation was started. Transfer attempts stopped without alternate transport, permission changes or a root upload. Restored access through the existing upload service is the immediate delivery dependency. Git HTTPS access from the cloud separately reported that a username was unavailable. The sealed source bundle and exact unsigned artifact are retained for the established authorized delivery path. The prepared configuration binds the verified unsigned APK hash. No candidate publication, receipt-bound CM signing, replacement or installed readback is recorded.

Original build receipts and staged artifacts remain under `verification/final-local-email/c162-2047e5f-optimized-delivery.PwoTbYD8/` and `verification/final-local-email/c162-native-lifecycle-reader-qa.XlO1fRTp/`. The release audit is under `verification/final-local-email/c162-2047e5f-delivery-static/verified.iKWaCT7x/`. The source bundle and transfer receipts are retained separately under `source-transfer/` and `verification/c162/cm-2047e5f/`.

The candidate’s physical folder-settings and attachment fixture rechecks remain open. Private account and provider operation, optimized runtime measurements, and broader app qualification remain open.
