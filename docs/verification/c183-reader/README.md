# C183 reader work in progress

**Superseding runtime finding:** C183 passed packaging but failed actual Android regex initialization in isolated QA. It was not installed on the personal app. [Failure and C184 correction](../c184-android-reader/README.md)

## Avoid a redundant selected-body copy

The selected reader can pass an authoritative, single textual viewable directly to the existing HTML processor. MIME selection, sanitization/cache validation, empty-body classification, plain fallback, attachment metadata and CID resolution retain their existing owners. Other multipart and crypto paths are unchanged.

The observed baseline `c183-reader-source-baseline.u8uxjn_k` reproduced three exact same-content identity failures; eight behavior controls passed. The candidate `c183-reader-source-candidate.7peyyalc` passed all 11 selected tests with zero failures, errors or skips. Both runs retained the original Gradle exit, JUnit reports and matching before/after source fingerprints. The candidate was tested against C182 `1b298c3bdc93f1c40eafce34268ddfc54f3ee113` plus binary diff `6ace0785083e90b7ef112db3c493db6655fe05a992099f9706f1c312a41befe8`; shared UI remained `cd7865cb6417fa3d7666b86e74327d417c7e96d6`.

The identity probes traverse real MIME extraction with a passthrough processor. They prove removal of the intermediate whole-source copy, not reduced sanitizer allocations, faster frames or device performance. Existing real-cache, alternate-MIME and decrypted-replacement controls pass. Independent source review found no blocker. This increment has not been packaged or installed.

## Bounded authored-paper dark treatment

Proven, explicitly dark-capable text-only white surfaces can now reveal the shared backdrop. Colored words retain a readable author-color mix, with native ink as the fallback. Authored dark-media rules, images, colored cards and complex styles remain outside this fallback. Traversal is bounded to 64 nodes, 512 CSS characters and 80 characters per accent declaration.

Baseline `c183-dark-baseline.kydebfsh` reproduced four expected failures with two passing controls. Candidate `c183-dark-candidate.gv8n7qu8` passed all six checks with stable inputs. Its base was `75342d3785a724e9589f9c204cdaf6da419222a4`, binary diff `ee17c2897412a879800a9e30d4dcdb7521c37f4d137c6991040f2887c0325351`, and shared UI cd7865cb. Council review caught a contrast issue against bright grain; the candidate now uses the actual shared page's painted range, including differing window/page palette and low-headroom controls. Its one retained palette/CSS pair contains no message data.

The Android fixture adds light/dark paper cases, a native-backdrop reference and a solid-accent contrast check. It has not yet been compiled or run. Actual Chromium contrast, layout and speed remain unqualified. Avatar grain and spare scheduling remain separate candidates. C182's failed caller-boundary runs remain unqualified; equal ambient samples do not resolve them. Production readiness remains open.

## Updated library, avatars and settings

C183 uses reviewed shared Native UI revision `709d991847f8f30440c3531db255942d398d4859`. The source manifest is `9d1803387fdbc54ecb88368e6d8445fcc5b60cd05c120e50300ddef726058753`. All 1,280 pinned source inputs were verified and the shared licenses are unchanged. The pin adds dropdown snap continuation, popup retirement guards and toggle indicator synchronization. The shared page, foreground and grain recipes are unchanged. Cache evidence is `c183-native-ui-709-cache.essov4n6`.

### Focused host evidence

| Scope | Verified result | Original receipts |
| --- | --- | --- |
| Reader source reuse at `cd7865cb` | Three baseline assertions showed that decoded authored, plain-text and CID-bearing sources were copied before use. Eight controls passed. The candidate passed all 11. These cases establish source reuse and preserved display content. | `c183-reader-source-baseline.u8uxjn_k`, `c183-reader-source-candidate.7peyyalc` |
| Dark authored paper at `cd7865cb` | Four baseline failures and two passing controls. All six candidate cases passed for the bounded class-painted and inline white-paper shapes, native accent fallback and authored contrast preservation. | `c183-dark-baseline.kydebfsh`, `c183-dark-candidate.gv8n7qu8` |
| Reader-generated avatar at `0d68ee6c` | The focused baseline reproduced the flat generated initials and passed its header control. The candidate passed four cases, including shared tile invalidation, independent drawable callbacks and photo crop/clip. | `c183-reader-avatar-latest-v2-baseline.c0bgvgv2`, `c183-reader-avatar-latest-v2-candidate.llcss8yo` |
| Reader/list/swipe/zoom at `0d68ee6c` | The corrected 13-case baseline reproduced four defects. Generated selection discs were flat, cached photos exceeded target size, a held swipe failed to restart after the neutral commit, and indexed excerpt zoom stayed at 14.0 instead of 24.5. Nine controls passed. This pin's candidate remains unqualified because its photo comparison used the raw view crop as the oracle. The corrected test uses the original Glide photo path through its unchanged generic image overload for the new pin. | `c183-reader-list-13-v2-baseline.l60n2mo5`, `c183-reader-list-13-v2-candidate.x5wdn605` |
| Settings import at `0d68ee6c` | The corrected six-case baseline reproduced the stale open wheel showing Show Previous Message after import committed Show Next Message. Five controls passed. The candidate passed all nine cases. | `c183-settings-import-v2-baseline.u5oocn3x`, `c183-settings-import-v2-candidate.uhqjebak` |
| Compose-generated avatar at `709d991` | The corrected baseline supplied and verified the shared texture before sampling the legacy chip. It reached the exact flat-grain assertion and passed the supplied thumbnail URI control. The candidate passed all three cases with stable inputs, including repaint of the already-bound detached chip after shared texture regeneration. | `c183-compose-avatar-709-v5-baseline.sx5wy11k`, `c183-compose-avatar-709-v5-candidate.0jgro0d3` |

Prior unqualified runs remain separate. The original reader avatar fixture timed out waiting for its drawable. The first list baseline hit an unstarted Koin application while Glide initialized its generated module. The first settings baseline had an uncaught test-thread exception. Compose v3 stopped at compilation after a missing Drawable import. Compose v4 delivered the chip but timed out waiting for a texture tile the legacy flat path never requested. Its URI control passed. Those attempts do not count as qualified regressions.

### Combined qualification and remaining work

The combined run `c183-709-combined-ui-candidate.0nbuxq6j` passed all 74 selected cases with original Gradle exit 0 and identical before/after inputs. It includes all 13 reader/list/photo/swipe/zoom controls against the corrected unchanged-Glide photo oracle, four cleaner cases, 11 source-reuse cases, and the remaining reader/settings/shared-control checks. APK packaging, artifact static checks, isolated device rendering and timing, and preserving personal install/readback remain pending. The theme v2 fixture has been applied and awaits compilation and rendered qualification. Keep each outcome attached to its original source, UI pin, artifact and receipt when it arrives.

C182 remains the last verified personal install for this candidate. Its three-open timing and light large-text RTL fixture runs remain **unqualified** because the caller changed. The diagnostic touch-to-body values of about 1,107 ms, 438 ms and 449 ms establish no accepted baseline or speedup. Captured images from the interrupted RTL run can support bounded layout observations only. The unresolved historical newsletter submission remains on hold. [C182 delivery evidence](../c182-reader/delivery.md)

A separate C182 timing diagnostic, `ce0912822e761593`, logged approximately 708.375, 368.779 and 342.714 ms from DOWN to body submission with animation scales at 0.5. The internal JUnit scenario exited 0, but the outer run exited 1 because caller focus and activity changed. Its original drain closed with no further output. The run remains unqualified and supplies no accepted A/B comparison for C183. These samples belong to a separate run from the earlier 1,107/438/449 ms diagnostic. The private historical receipt is `fresh-timing-unqualified.json`.

The combined source was HEAD `28565f1d7aa0f60edaa61510fdc8dec1e7111f8d` plus binary diff `ef401922ad7b33a381109713e689b1191aa13b65df4f24b7b201b1919d9765ed`. All-input fingerprint: `4a3c3d32b3fe421010cc434a439bb6182751a0109ecf9f5c29f1a553b180bc60`; production fingerprint: `73ba3a7dd2837a7e93ffc7b6a474d864af340894241e47cecf969d531bf9895a`. Independent source councils found no additional blocker in these changes. This does not qualify device speed or whole-app behavior.

A separate review found a remaining attachment-summary insertion above the body during pending-to-settled handoff. Its reproduction and correction remain open, along with early touch rendering and measured normal-speed frames. The new theme-recreation fixture checks retirement and exact media-theme pixels; its pool trace does not identify which particular renderer was checked out.
