# C184 Android reader recovery

## Observed C183 platform failure

Published C183 source `f69201f8f0d80585426c500197274cc556aa5bd8` passed 74 combined host checks and three composer-avatar cases. Both cloud package graphs and static checks passed. The production unsigned APK is 8,066,466 bytes, SHA-256 `17d39867e45b3c23e1d4407cd0e84bd50feb5a4f3c7fd4e65e2c4c918a26f410`. It is **not approved for personal installation**. Personal CM remains C182.

The preserving QA update and independent readback passed for target `6f3363950c5e232be9e1b13598fa7f8fa1e1dfc538d875793541510834ae38ea` and runner `c285190c1e1e4de8034318f3e9940d18c61e85fa09a4195b299a230aaf3537e1`. The actual Android light-paper case `b88c96d337c38d58` then failed during `ReaderNeutralPaper` class initialization. Android ICU rejects the unescaped literal closing brace in `classRule`; desktop Java had accepted it. This affects message processing, not just the test parser.

The original instrument process returned 0, but its JUnit transcript reports one failure. The outer wrapper returned 1 and drained closed. The transcript is 10,121 bytes, SHA-256 `dac2eba0aea9af153c96ad9f44acf40de40be501b8fc16996ca23d116e308a38`, retained through the native download tool. The owned display 375 closed with zero lingering activities or escapes; the caller-after focused-window observation was unavailable, so caller preservation is **unknown** and the run remains **unqualified**. No rendered paper frame was produced. The original failed run is not replayed or relabeled.

## Minimal correction

Escape the closing class-rule brace explicitly. The fixture additionally verifies that the real Android sanitizer marks the bounded class/inline surfaces and preserves authored dark-media rules. Native host ICU 76 rejects the original pattern with status 66305, accepts the corrected pattern, and passes five matching controls covering valid class spacing, multiple rules, nested rules and a missing brace. This is grammar evidence, not rebuilt Android or rendered acceptance.

The focused host run `c184-icu-candidate.slm_z149` passed all six existing cleaner and dark-CSS cases with original Gradle exit 0 and matching input fingerprints. The tested base is `f69201f8` plus binary diff `bc5a37386dd8eb03ff1c85a711278fd65fc2653ea239395a96cea3f71551a2b0`. Corrected QA and production packaging, physical light/dark/recreation/pending captures, and personal delivery remain pending. Native UI remains the reviewed `709d991847f8f30440c3531db255942d398d4859` pin. The separate early touch renderer, attachment layout handoff and bulk-save result ownership candidates remain outside this recovery. No device speedup or whole-app readiness is established.
