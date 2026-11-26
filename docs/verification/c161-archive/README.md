# C161 Archive save and recovery verification

C161 is a cloud-local Archive follow-up for storing an explicit folder choice and restoring a usable Retry action after a failed save. C160 remains installed from application producer `35fbf33` with shared UI `416229b`. The C161 application source remains local and uninstalled. No publication, device interaction or provider authorization was performed for this follow-up.

The frozen candidate is `75c9bba03148f5b8819b5e39c19a8916f5db350b` (tree `a261beaedbcdbd4ca1bd6f0b76e4185801be35f9`). All 51 cloud-local checks passed, with no failures, errors or skips. This covers 16 backend updater checks and 35 feature checks, including four rendered Archive cases. The final run exited 0 (original `99075`, terminal `5c59e8`). [Final reports](c161-archive-candidate-v3/)

## Backend save

The same-ID regression starts with an automatically detected Archive folder and explicitly saves the same folder as manual. It checks the stored folder ID and selection mode after the updater settles. This exercises the backend distinction between unchanged folder identity and changed selection mode. At `707b15e`, the backend check reproduced the selection-mode failure while the two original host cases passed (original `55079`, terminal `02d7fb`, exit 1). The larger updater suite at test-only `92d396` passed nine cases and reproduced two expected failures (original `80880`, terminal `e44c63`, exit 1). The same-ID save left the mode automatic, and a stale automatic refresh replaced newer folder 7 with folder 5. Candidate source was integrated after both baseline runs. [Initial baseline](c161-archive-baseline/) · [Full updater baseline](c161-updater-baseline/)

## Rendered keyboard and error recovery

The separate light and dark host fixture targets the real Archive sheet and window key dispatch with synthetic folder data and a controlled presenter. It is designed to cover keyboard traversal, selecting a folder, activating Done, disabled controls during a save attempt, failure recovery, paging, and a second Done action for the same selection. Host presenter events and captured frames establish UI behavior in the fixture. The backend save result comes from its own test.

The original light and dark cases passed their initial assertions. Visual inspection still found a focus defect outside the original pass criteria. The sealed original captures and metrics are retained. The stricter V2 baseline at `92d396` reproduced four expected failures (original `74796`, terminal `942d0b`, exit 1). In both keyboard cases, focus moved from Done to the sheet handle and the immediate retry action and label were entirely outside the visible area. The touch and explicitly moved-focus controls did not steal focus, but the failure reason remained clipped at the outer bottom. [Strict baseline XML and 24 frames](c161-archive-v2-baseline/) [Original host captures](c161-archive-baseline/frames/)

## Integrated candidate

Exact source `658bd0a5ff7065b812298d74d2e6e0cd6b4baacf`, tree `5dcf8d3c294b5a0a3f46afac722b02746cfbc1d0`, integrates the independently reviewed backend V3, candidate controls and Archive UI recovery patches. The separate V3 render fixture adds Shift+Tab and Tab traversal plus a single fragment result check after the second save. The first candidate run compiled production, then stopped on four nullable assertion receiver errors in the new tests (original `62186`, terminal `ada348`, exit 1). There are no fresh candidate XML reports or frames from that run. The prior updater baseline XML copied by the runner is explicitly excluded from candidate evidence. [Compile result and attribution](candidate-compile-attempt/)

Test-only `ecdfebfca57a5f381cc0010f7cb58ff34a125667`, tree `156f856b115be7aabf5e5f512c42088c6517a6c9`, corrects those assertion types. Production code remains that of `658bd0a`. The combined graph at `ecdfebf` passed 46 of 50 checks (original `50632`, terminal `8e80ef`, exit 1). The updater passed 15 of 16 and Set Archive passed four of five. The two failures compared exception identity after coroutine recovery even though the actual exception types and messages matched. Motion (14), lookup (1), effect delivery (2) and Create Archive (8) all passed. [XML and frames](c161-archive-candidate-v2/)

Two of the four strict render cases passed. Touch and explicit moved-focus preserved focus, and the error was fully visible at the outer bottom. In both keyboard cases, Done kept focus, but the immediate Retry action and label were still entirely offscreen. Visual review also found faint focus paint. These findings informed the frozen follow-up. It waits for the resized error body and requests normal viewport reveal, opts only Archive actions into the shared focus outline, uses generic missing-account error copy with a regression check and compares recovered exception types and messages. The final graph passed.

## Final rendered Archive recovery

All four strict host render cases passed, with 32 PNGs and four geometry reports retained. Root reviewed both keyboard themes. At 320 × 480 and 2× text, the immediate error spanned y248–354 and the focused Done control was fully visible at y426–480. Keyboard retry produced two attempts for folder 7 and one dismissal result. The touch and moved-focus cases exercised error visibility without stealing focus. The prior focus sample had zero qualifying columns on all four action/theme comparisons. Final Create and Done passed the ≥3:1 two-pixel comparative focus-edge threshold in all sampled top and bottom columns, 117 for Create and 56 for Done in each theme. All eight matched passive crops were pixel-identical. [Focus analysis](focus-analysis/final.json) [Final frames and geometry](c161-archive-candidate-v3/frames/)

The independent original seal check verified all 57 entries after changing to the directory from which the manifest paths resolve. The first invocation could not read those relative paths. [Seal verification receipt](original-seal-check.json)

The save and failure sequence used synthetic data and a controlled presenter. Backend persistence and stale-update behavior were verified separately in the updater and use-case tests using in-memory account and repository boundaries. Folder metadata and account preferences remain separate writes: this is not a cross-store atomic transaction, and a deletion racing between the folder check and account write remains outside the verified guarantee.

## Historical scope

C160 evidence includes the C158 nested Archive case at `f77c86a`. Its light 2× accessibility scroll moved the inner list 0 → 144 → 0 px while the outer sheet stayed at 161 px. The restored frame matched the initial frame. The error was partly outside the viewport at the outer bottom, no keyboard focus was held, and the single selection event for folder ID 2 did not exercise saving. The C152 outer backward and C153 Page Up/Down checks retain their original scope.

Physical input, spoken accessibility, device rendering and latency are outside these cloud-local checks. No real account change or provider consent is part of this follow-up.

Independent source/data, native/lifecycle and rendered-UI reviewers cleared this bounded Archive route after the final results. This is not a whole-app or release signoff.

[Run index](status.json) · [Portable checksums](SHA256SUMS)
