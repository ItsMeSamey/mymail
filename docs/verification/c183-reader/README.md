# C183 reader work in progress

## Avoid a redundant selected-body copy

The selected reader can pass an authoritative, single textual viewable directly to the existing HTML processor. MIME selection, sanitization/cache validation, empty-body classification, plain fallback, attachment metadata and CID resolution retain their existing owners. Other multipart and crypto paths are unchanged.

The observed baseline `c183-reader-source-baseline.u8uxjn_k` reproduced three exact same-content identity failures; eight behavior controls passed. The candidate `c183-reader-source-candidate.7peyyalc` passed all 11 selected tests with zero failures, errors or skips. Both runs retained the original Gradle exit, JUnit reports and matching before/after source fingerprints. The candidate was tested against C182 `1b298c3bdc93f1c40eafce34268ddfc54f3ee113` plus binary diff `6ace0785083e90b7ef112db3c493db6655fe05a992099f9706f1c312a41befe8`; shared UI remained `cd7865cb6417fa3d7666b86e74327d417c7e96d6`.

The identity probes traverse real MIME extraction with a passthrough processor. They prove removal of the intermediate whole-source copy, not reduced sanitizer allocations, faster frames or device performance. Existing real-cache, alternate-MIME and decrypted-replacement controls pass. Independent source review found no blocker. This increment has not been packaged or installed.

## Bounded authored-paper dark treatment

Proven, explicitly dark-capable text-only white surfaces can now reveal the shared backdrop. Colored words retain a readable author-color mix, with native ink as the fallback. Authored dark-media rules, images, colored cards and complex styles remain outside this fallback. Traversal is bounded to 64 nodes, 512 CSS characters and 80 characters per accent declaration.

Baseline `c183-dark-baseline.kydebfsh` reproduced four expected failures with two passing controls. Candidate `c183-dark-candidate.gv8n7qu8` passed all six checks with stable inputs. Its base was `75342d3785a724e9589f9c204cdaf6da419222a4`, binary diff `ee17c2897412a879800a9e30d4dcdb7521c37f4d137c6991040f2887c0325351`, and shared UI cd7865cb. Council review caught a contrast issue against bright grain; the candidate now uses the actual shared page's painted range, including differing window/page palette and low-headroom controls. Its one retained palette/CSS pair contains no message data.

The Android fixture adds light/dark paper cases, a native-backdrop reference and a solid-accent contrast check. It has not yet been compiled or run. Actual Chromium contrast, layout and speed remain unqualified. Avatar grain and spare scheduling remain separate candidates. C182's failed caller-boundary runs remain unqualified; equal ambient samples do not resolve them. Production readiness remains open.
