# C176 reader construction and shared UI qualification

This increment removes redundant initial text-color transitions from XML-owned labels and reuses native palette/selector resolution during one reader inflation. Reuse is limited to the same thread and exact themed Context. Nested inflation restores the outer scope even after an exception. A later inflation or appearance bind resolves the current theme again.

The shared NativeText extension preserves its existing public constructor and behavior. An opt-in protected constructor lets an XML subclass supply its initial ink synchronously. Attached role changes retain their existing transitions. These changes address work observed in the C174 ART sample; no physical speedup is established by host tests or sampling counts.

## Retained evidence

| Cloud run | Result |
| --- | --- |
| c176-baseline.e0x41eku | 28 tests, three expected failures: one initial transition registration per XML label; eight palette reads instead of two; four reads instead of two across nested exception recovery. |
| c176-candidate.ll6w8cpt | 76 tests, one failure. All 28 XML cases passed; account badge, toolbar, settings and progress cases passed. Export backdrop expected flat black, contrary to the shared AMOLED grain recipe. Four native library test classes did not execute because their exact Robolectric runtime artifact was absent from the offline cache. Shared Android fixture compilation passed. |
| c176-candidate.lye4momy | Revised export backdrop test passed, comparing all 4,096 ordered pixels against independently created shared light/dark backdrops and retaining drawable identity across the round trip. The four shared classes still did not execute: restoring the artifact bytes alone did not restore Gradle's offline artifact metadata. |

The initial library candidate was 244a1d5d9851c1c080521f17d81d486c0ec8737f, based on upstream a8d0d2605af61510e4cc08960aa62aa5b02df28d. Upstream subsequently advanced to 5a986b374e34ffc347246e823ca9d039168b8c5f. The combined candidate is f908a4982b0b9af44c9f3a46569fe68cde837bd0, tree f449c5a00687fced7dbf91d62de223888018974e, with 1,274 hashed inputs. The combined run `c176-candidate.4g_xysan` passed all 106 focused tests with zero failures, errors or skips in 419.81 seconds. Shared Android fixture compilation succeeded and all recorded source inputs stayed stable. This revision was pushed normally and independently read back from shared UI main.

Exact source inputs, commands, original failures and XML are retained with each run under /workspace/verification/final-local-email. Restored dependency provenance is in /workspace/verification/c176/restored-native-runtime.json. Old staged APKs remain readable through their original paths; verified relocation receipts are in /workspace/verification/c176/retained-apk-storage.json.

## Pending

Optimized packaging and artifact provenance; physical Android visual/latency qualification; preserving CM delivery. The separate touch-down rendering and no-renavigation proposal remains outside this increment pending lifecycle/geometry corrections and observed regression checks. Private-provider flows and whole-app acceptance remain unqualified.

The first publication attempt stopped before authentication because this isolated checkout lacked the existing URL-scoped Git credential helper. Reusing the configured helper for the command succeeded; no credential values were copied or printed.
