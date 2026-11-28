# C196 target-owned release benchmark

The C195 full-R8 candidate built successfully, but its companion test APK still referenced app resources and domain APIs removed or renamed by the target optimizer. The exact Function5 callback audit passed; the ordinary fixture linkage failed. Neither arm was installed. Original failures and artifacts remain under `/workspace/verification/final-local-email/c195-reader-exact-entry-candidate.zzo3gc1k` and `/workspace/verification/c195/candidate-scoped-abi`.

This increment moves the existing ordinary plain/HTML scenario into the benchmark target. A separate Java companion enters two kept methods using only Android Instrumentation and Bundle. The normal visual instrumentation is unchanged. The benchmark remains nondebuggable, fully optimized, offline, and separate from the personal app. It preserves source-bound input, signature and package checks, per-session account ownership, cleanup, private-display focus, exact submitted-document checks and original timing boundaries.

The target component factory registers the application activity observer before application startup. Both entry points reject any live target activity before accessing the account store; stopped activities remain tracked until destruction. Review found and corrected the initially missing check on the account-guard route.

The integrated patch passed source comparison and two independent source reviews. Both optimized release arms built, and source selection, merged manifests and emitted SDK bridge linkage passed static checks. The candidate wrapper initially rejected two generated AGP classes; that original failure remains recorded alongside the separately reviewed successful static continuation. Device lifecycle and timing qualification remain pending. The existing six HTML host checks and nineteen distinct UI controls are retained without being rerun. No physical speedup, whole-app readiness, private-provider validation or personal installation is claimed.

## Retained zoom and held viewport recovery

A retained WebView now receives the final font-scaled text zoom once, preserving the embedder override even when the value is unchanged. A held swipe presentation watches its actual viewport geometry after reveal, hides a stale-size renderer behind the indexed preview, and requires a fresh visual fence before showing it again. Returning to the original geometry before pre-draw can reuse the same committed document. Lifecycle and selection retirement remove the watcher.

The exact five-case host baseline reproduced three expected failures and passed two positive controls. The candidate passed all five without skips or errors. Independent review verified the six XML report hashes and unchanged tests between the two arms. Original dependency failures ran zero tests and remain separate from these results.

- Baseline: `c196-zoom-viewport-host-v3-baseline.3umxiz76`, source diff `d2caabacd79079ca6ed71a239be7fae05a6798b6c0469358d22ec0b14081823c`.
- Candidate: `c196-zoom-viewport-host-v3-candidate.ataysrtu`, source diff `f7d7940d5b5aafe03ac1f618bc81a07544e753a80549a6232562b2683b79a977`.

Both use the C196 producer and UI revision `af4653f92a43da7e4323e1546008f2927d9312ea`. These controls establish the state transitions, not a measured Android rendering speedup.


## Nonblocking selected-account startup

Reader startup uses the account manager's nonblocking published-account lookup. On a miss, it performs the mandatory authoritative lookup off the UI thread. A delayed result can attach only to its original view, message, parent and selected page. Cancellation or a newer selection retires that pending start. The reader publishes its started state only after assigning the account, so an indexed header refresh cannot read an uninitialized or previous account.

The six-case host baseline reproduced five main-thread blocking lookups and one unnecessary lookup despite a published account. The candidate passed all six without errors or skips, including policy refresh during contention and cancellation followed by reentry. Independent review checked both XML hashes, identical witnesses and stable source snapshots. This does not qualify a full Android stop/resume cycle or device timing.

- Baseline: `c196-account-start-host-baseline.mv_yu2ab`, effective source diff `a556ab7fa923896911917094e00e91cccf3ca3b9eaa6b61d556ce6fe1450bea5`.
- Candidate: `c196-account-start-host-candidate.afeqovy9`, effective source diff `de4beb1ff22056c1aba46e48ddcabdbc39825001cc467908331129fe31722bfd`.
