# C174 plain-reader ART diagnostic

One optimized QA fast-open run passed on the phone. From the synthetic click, selected reader XML inflation began at **80.45 ms** and finished at **158.63 ms**, an elapsed interval of **78.18 ms** under sampling. The matching body frame was submitted at **648.76 ms**. The click-to-submitted-frame interval includes first layout. The fixture has no independent timestamp for completion of that layout.

| Milestone | Milliseconds from click |
| --- | ---: |
| Click handler returned | 39.85 |
| Selected reader XML inflation began / ended | 80.45 / 158.63 |
| Header binding began / ended | 201.98 / 206.02 |
| Fixture observed matching header | 279.38 |
| Body container inflation began / ended | 308.56 / 320.83 |
| Document load dispatched / matching document committed | 335.09 / 459.96 |
| Production visual fence / matching body frame submitted | 479.72 / 648.76 |
| Exact body found / drawable body verified | 698.15 / 708.75 |
| Route settled | 710.42 |

The ART decoder found eight main-thread transition groups inside selected XML inflation. One stack reached `AnimationScaleReader` construction through `NativeText.applyColor` and `ViewColorTransition`. Another reached color-space response through `NativeColorScheme.copy` and luminance calculation. Two showed native view construction through `NonLockingScrollView` and `BottomBaselineTextView` / `NativeXmlTextView`. The remaining four ended in a resource flag lookup, class lookup, or one of two vendor framework WebView checks. A vendor check during view inflation does not establish creation of a new Chromium renderer.

Across the click-to-submitted-frame interval, 65 recorded main-thread transition groups included Binder calls, resource access and constraint-layout work. The sampler requested an 8 ms interval and used the ART dual clock. Each count describes a timestamp at which a recorded stack changed. Sampling overhead, unobserved calls between samples and unchanged stacks preclude assigning the 78.18 ms to individual methods or using this diagnostic as an unsampled latency baseline.

## Artifacts and custody

Source `bdcd7ad3566ba75721b279802765cd7b031856bd`. The tested QA target SHA-256 was `885c5c29efbc1415c7869eebd7f942636fad9037eee69f5749142608a098f93f` and its instrumentation runner SHA-256 was `3172e96b96b2792d50c83e8b278e01c9c4bfc4e47436c48cdabe0b6f8b5c9057`. The run used the isolated QA package and synthetic mail. The personal app was untouched. The private display released after 31 drained frames and two local input checks, with zero unresolved escapes. The caller boundary remained unchanged and the QA process was absent afterward.

| Native download | Bytes | SHA-256 |
| --- | ---: | --- |
| Original instrumentation transcript | 6,914 | `490a6cd63a740b6d12f6be4b7a1a25c353b4ae6ec2e42d7856d073bea21fec9c` |
| Original ART trace | 242,837 | `7787dcc35c53bcc7f65c9acd8fc50cd2b0d064a61c3d29abb72cbee016dca4aa` |
| Full derived stack JSON | 146,968 | `53cc4e9f30fa79dcda3b8067c0a07ff410c3a1ede82d51966a3fcbf93f2d7677` |

An intermediate stdout preview lost its first 96,603 bytes. Native download preserved the complete stack JSON, with its byte count and digest matching the analysis receipt. The compact summaries and closed process receipts support the observations above.
