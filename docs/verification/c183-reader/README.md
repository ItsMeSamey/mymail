# C183 reader work in progress

## Avoid a redundant selected-body copy

The selected reader can pass an authoritative, single textual viewable directly to the existing HTML processor. MIME selection, sanitization/cache validation, empty-body classification, plain fallback, attachment metadata and CID resolution retain their existing owners. Other multipart and crypto paths are unchanged.

The observed baseline `c183-reader-source-baseline.u8uxjn_k` reproduced three exact same-content identity failures; eight behavior controls passed. The candidate `c183-reader-source-candidate.7peyyalc` passed all 11 selected tests with zero failures, errors or skips. Both runs retained the original Gradle exit, JUnit reports and matching before/after source fingerprints. The candidate was tested against C182 `1b298c3bdc93f1c40eafce34268ddfc54f3ee113` plus binary diff `6ace0785083e90b7ef112db3c493db6655fe05a992099f9706f1c312a41befe8`; shared UI remained `cd7865cb6417fa3d7666b86e74327d417c7e96d6`.

The identity probes traverse real MIME extraction with a passthrough processor. They prove removal of the intermediate whole-source copy, not reduced sanitizer allocations, faster frames or device performance. Existing real-cache, alternate-MIME and decrypted-replacement controls pass. Independent source review found no blocker. This increment has not been packaged or installed.

Avatar grain, authored-paper dark treatment and earlier spare scheduling remain separate candidates. The original C182 timing and light/large-text/RTL runs that failed the caller-boundary check remain unqualified; equal ambient samples do not resolve those failures. Production readiness and device speed are not established by these host tests.
