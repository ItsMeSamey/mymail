# C176 artifacts and physical observations

Producer `7f1607ffb10106d887be8f2beabd2487b4bad792`, tree `4dcea30b36712ad6d720b2176fde750db21e2c08`, uses published shared UI `f908a4982b0b9af44c9f3a46569fe68cde837bd0`. Both repositories were independently read back from main. All 106 focused host checks and shared Android fixture compilation passed.

| Artifact | Bytes | SHA-256 |
| --- | ---: | --- |
| Unsigned production APK | 8,049,874 | `be9b276109014b06cf40592c25ad7178c7493e805bd0b80fb99d8b6c2a5a9ce4` |
| Isolated QA target | 13,643,536 | `a3a662fc5136fa2bb1d3fe8ba674b149b232fd3e4c3c48d9aa50479dd270a1ba` |
| Isolated QA companion | 9,196,268 | `1c32ecba11335afec43b221893ac76b9866630ce995cf8c8eedd8dbb34d196c1` |

Production build `c176-optimized-delivery.J1IkWLFx` passed exact static qualification, 16 KiB alignment and legal-payload checks. QA build `c176-reader-qa.g2VBWkia` passed package/certificate/isolation and compiled reader ABI checks. Original source fingerprints and compressed R8 mappings remain with these cloud receipts. Regenerable raw maps were retired only after digest verification of the retained archives.

The QA pair and scripts reached CM through native file uploads. Both QA replacements and the independent readback passed, preserving UIDs, data-directory identities, first-install timestamps and grants. The personal C166 app remained unchanged. C176 production signing and personal installation have not occurred.

## Compact multipart swipe

Nonce `30695e482a347b1e`, display 358: UNQUALIFIED. The natural idle spare gate passed, unlike C174. The first held-drag composite predicate then timed out at CompactReaderBehaviorTest line 397. That predicate includes pager geometry, header and menu ownership, cover and renderer checks; the transcript does not identify which failed. The display reported 82 drained frames, 17 local input events, release, no escapes and no lingering owned activities. The caller boundary was unchanged and QA was absent afterward. No replay was made.

The complete 4,914-byte transcript was downloaded natively, SHA-256 `3084ff50a55360d6efe317d7c546bea3d5267f81e8284778a7a71334f2fac380`. The single selected-header capture was separately verified against its exact APK, source, fixture and display metadata and visually reviewed: naked subject, right-side star, aligned body gutter and shared dark texture. It does not qualify the pending swipe. PNG SHA-256 `4527db1aec6190e427517b74fe3ed02b2f902e8f5e0773c81d464ee08ca05713`; metadata SHA-256 `964e8e4b9a90dc7ed51e1ac84ce4f54caf07a11972934c252695e0fdd0b72dc4`.

## Touch-open observations

Nonce `2b838e21d2b265fc`, display 359: UNQUALIFIED because the primary caller boundary changed. The origin of that change is not established. Instrumentation and owned-display witnesses passed; the display was released with no escapes or lingering activities and QA was absent. The complete 13,694-byte transcript was downloaded natively, SHA-256 `b64e391eeaad3b67a45c04c35226bcf3ddedd0dff8feef5ad29695e8bdb6802d`. No replay was made.

The observed drawable-body times were 840/516/529 ms; submitted body frames were 788/490/415 ms. The first open recorded eight missed frame deadlines. Warm opens reused the same WebView and recorded zero missed deadlines, which does not establish zero lag. The first two opens began adjacent inflation before their submitted body frame. The selected XML intervals were approximately 55/52/37 ms. These are observations from debuggable, shrunk, isolated visual QA with unchanged 0.5× system animation settings. They do not establish production performance, a controlled speedup, 1× smoothness or a comparison with Thunderbird.

Private native receipts and parsed observations are retained under `/workspace/verification/c176/delivery`. Earlier failures and UNKNOWN receipts remain unchanged. Menu invalidation, held-source rebinding and first-frame scheduling are being qualified separately; private-provider workflows and whole-app acceptance remain unfinished.
