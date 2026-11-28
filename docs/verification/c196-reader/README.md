# C196 target-owned release benchmark

The C195 full-R8 candidate built successfully, but its companion test APK still referenced app resources and domain APIs removed or renamed by the target optimizer. The exact Function5 callback audit passed; the ordinary fixture linkage failed. Neither arm was installed. Original failures and artifacts remain under `/workspace/verification/final-local-email/c195-reader-exact-entry-candidate.zzo3gc1k` and `/workspace/verification/c195/candidate-scoped-abi`.

This increment moves the existing ordinary plain/HTML scenario into the benchmark target. A separate Java companion enters two kept methods using only Android Instrumentation and Bundle. The normal visual instrumentation is unchanged. The benchmark remains nondebuggable, fully optimized, offline, and separate from the personal app. It preserves source-bound input, signature and package checks, per-session account ownership, cleanup, private-display focus, exact submitted-document checks and original timing boundaries.

The target component factory registers the application activity observer before application startup. Both entry points reject any live target activity before accessing the account store; stopped activities remain tracked until destruction. Review found and corrected the initially missing check on the account-guard route.

The integrated patch passed source comparison and two independent source reviews. Actual release source selection, compilation, merged manifests, emitted SDK bridge linkage and on-device lifecycle/timing remain pending. The existing six HTML host checks and nineteen distinct UI controls are retained without being rerun. No physical speedup, whole-app readiness, private-provider validation or personal installation is claimed.
