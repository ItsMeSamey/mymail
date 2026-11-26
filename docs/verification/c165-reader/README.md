# C165 reader candidate qualification

The production host qualification used Email source `da46d553ee05142b03bd9230d175529e95d3d623`, tree `ac142cb6546d89e3000104deb65780f402987bdf`. Shared UI is pinned to `31d5ecc1b8459d4325a268e53403285c045305e0`. Independent readback verified all 1,231 pinned inputs. The delta changes three production files and adds two tests. It avoids repeated inline morph layout requests when rounded height is unchanged and avoids allocating a font observer for paragraphs created after emoji fonts are ready. Child layout requests, pending-font readiness races and observer cleanup remain covered by the existing ownership paths. [UI input delta](/workspace/scratch/c165-ui-pin-31d5ecc1/input-delta.json)

## Newsletter rendering

The sanitizer now retains an authored root class when its serialized attribute fits the bounded format. Reader recognition accepts that exact root form and preserves its generated-head detection and image policy. The fix leaves other root attributes stripped and leaves cached documents process-local.

The standalone suite ran 11 cases against both sources. Baseline failed the two new escaped-root-class and reader-recognition cases. The patched source passed all 11. A synthetic authored newsletter rendered at **1.09:1 before** and **11.90:1 after** in dark mode. Its light fixture measured 16.10:1 before and 15.42:1 after. These are local browser fixture contrast measurements. Android WebView rendering for this change remains unqualified. [Baseline JUnit](/workspace/verification/c165/newsletter-root/baseline/junit.txt) · [Candidate JUnit](/workspace/verification/c165/newsletter-root/candidate/junit.txt) · [Contrast and colors](/workspace/verification/c165/newsletter-root/render.json)

## Reader menu and lookahead

The toolbar host suite passed 16 cases on exact `b811cdf70d6c0029830fbcc0a7e0a8208591dd65`. It covers narrow overflow activation through the existing Delete command and rejection of stale input on resize. An earlier preflight used an abbreviated expected revision and dispatched no build. [Toolbar results](/workspace/verification/c165/overflow-host/results.json)

A synthetic host SQLite 3.53.1 query-plan check found that the existing child check scans the message-parts table. A proposed root-index predicate brought the synthetic 100,000-row lookup from about 2.82 ms to 3.5 µs, but it changed admission on an inconsistent cross-root parent. The candidate therefore was not adopted. These microbenchmarks measure a synthetic query and do not establish physical swipe or load speed. [Plan and counterexample](/workspace/verification/c165/swipe-query-plan/results.txt)

## Host recovery and delivery

The first combined lane at frozen `da46d553` exited 1. All six shared UI checks failed while Robolectric 4.15.1 extracted its native runtime to a temporary directory, reporting `No space left on device`. The remaining tasks did not run. Cleanup reclaimed an unused native runtime distribution and generated app intermediates. The staged APKs and mapping archives were retained. [Original run](/workspace/verification/final-local-email/c165-reader-host.snTIIaBk) · [Raw test XML](/workspace/verification/c165/initial-native-host) · [Intermediate rotation receipt](/workspace/verification/c165/inactive-app-intermediates-rotation.json)

The retry used the same Email source and a test-only init script to align shared UI with Email’s declared Robolectric 4.17 runtime. It recorded 119 of 120 passes. All six shared UI, 60 HTML cleaner, 11 reader theme-slot, and 16 toolbar cases passed. The one reader render case failed because its evidence directory had not been created. The isolated render retry exited 0 in 1m 4s and produced eight PNGs and four geometry TSVs. Independent UI review found all eight decoded images pixel-identical and all four TSVs byte-identical to C164. These are host results, with the original failed lanes retained. [Recovery results](/workspace/verification/c165/recovery-host/results.json) · [Render retry](/workspace/verification/c165/render-recovery/results.json) · [Frames](/workspace/verification/c165/header-frames) · [Test-only runtime init script](/workspace/scratch/c165-static/email-test-runtime.init.gradle)

The isolated QA pair from `a7095f3a393352d53586aa763f8efad84e297aa8` (tree `4505651bbef9eef1e48b4a62798b3e95dc2784ca`) passed its staging audit. The app is 13,576,844 bytes (SHA-256 `bab00ed582196d106e9fde133bb87345069a041f3004b00c6b160a566e67def3`) and the instrumentation APK is 9,050,504 bytes (SHA-256 `58922bfc317a4d7abd477a9eae5caacd40c25ce12990c75560be0bf6bbfa7aba`). The new Android newsletter fixture and compact reader test both have runtime JUnit annotations. All non-DEX ZIP members match C164 byte-for-byte. The 780,741-byte app difference and 4,222,177-byte test difference are accounted for by ZIP layout and DEX changes. The test DEX itself grew by 5,680 bytes. The verified C164 unsigned delivery APK already has zero unclaimed inter-member bytes. [QA static receipt](/workspace/verification/final-local-email/c165-reader-qa.AWOoSoDi/qa-static.json) · [ZIP and DEX accounting](/workspace/verification/c165/qa-package-size-accounting.json)

The final producer is `6f09862b86c6bcfc8ffd0a33d4bacfe7728940a0` (tree `8b55a8b57119aba2f5028faf03707c2bfe1dfb1f`) with UI `31d5ecc1`. Its only changes since the verified QA pair are foreground and monochrome launcher resources and the editable SVG. The shared grain plate is unchanged. Two host icon cases passed on SDK 28 and 35 in 1m 23s and produced 28 PNGs and two geometry reports. [Icon results](/workspace/verification/c165/icon-host/results.json) · [Native frames](/workspace/verification/c165/icon-frames)

Final-source QA passed in 4m 47s. The target APK is **13,576,744 bytes**, SHA-256 `865566839d3509d40dfc6a5723f6dd1b4f5736f7b3462654630eaa4d2e7c88fb`. The instrumentation APK is **9,050,504 bytes**, SHA-256 `58922bfc317a4d7abd477a9eae5caacd40c25ce12990c75560be0bf6bbfa7aba`. Independent readback verified the signed pair, target package, no Internet permission, 16 KiB alignment and the 15 archived mapping hashes and sizes. Compared with the earlier `a7095f3` QA pair, only the target’s two icon-vector payloads changed. The runner APK is byte-identical and carries the already-audited newsletter and compact-reader JUnit methods and isolation guard strings. [Exact final QA receipt](/workspace/verification/final-local-email/c165-final-reader-qa.Mj84snXm/qa-static.json)

The final optimized delivery build passed in 8m 25s. The staged unsigned APK is **8,032,326 bytes**, SHA-256 `83151e4ff078994272e8e51d38c7fa6465c56a3585d0be40f8dda80174d76f01`. Independent readback verified the APK and all eight archived R8 outputs against their recorded hashes and sizes. The static audit passed the existing package `app.smallthings.email.debug`, version `0.1.0`, code 4, manifest and referenced XML policy, flags, demo compatibility, four persisted worker classes, MCP worker constructor, Glide registration and icon checks. All 161 selected runtime artifacts were readable with no unmatched packaged legal text in the audit. [Artifact receipt](/workspace/verification/final-local-email/c165-optimized-delivery.StGB6L21/artifact.json) · [Static result](/workspace/verification/final-local-email/c165-delivery-static/verified.KHCSoPFw/result.json)

The candidate is 104 bytes smaller than the verified C164 unsigned APK. The two launcher vectors are the only named compiled file resources that changed. The resource table and packaged legal payloads are byte-identical, the active OkHttp suffix list matches, and the unused Apache suffix list remains absent. [Size and resource comparison](/workspace/verification/final-local-email/c165-delivery-static/verified.KHCSoPFw/packaged-size.json)

The last verified CM install remains `5337d0e`. C165 still needs device rendering, reader open and swipe latency measurements, launcher icon acceptance, CM signing, and installation readback. Provider access, credential handling, and account migration are outside the current delivery scope. The completed C164 offline staging receipt is historical. [Historical C164 qualification](../c164-reader/README.md)

The final incremental Email source bundle from `5337d0e` to `6f09862` passed Git bundle verification and has SHA-256 `398f10fe9118bbda867e6b7346f699efb96792885460cbe71a957c44c8fa6f12`. The earlier `da46d553` source bundle remains archived. [Final source bundle](/workspace/verification/c165/email-source-6f09862.bundle) · [Earlier source bundle](/workspace/verification/c165/email-source-da46d55.bundle)

The paired Mail source candidate is `fbb2d724`, based on UI `31d5ecc1`. Its source bundle has SHA-256 `d3b532f6d0002928f6ea3f0e8748223ec9fbf8d501d8d699710c0e43a6c628c5`. [Mail source bundle](/workspace/scratch/c165-mail-section-31d5ecc1/mail-section-31d5ecc1.bundle)

## Remaining delivery dependencies

The CM native upload receipts returned `permission_denied` for the APK transfer
although the selected Termux project directory was writable. Those receipts remain
preserved; no alternate APK transfer or permission change was attempted. Cloud Git
publication lacks authentication. The final source bundle and separately reviewed
Mail library bundle are prepared, unpublished artifacts. The application consumes
published shared UI `31d5ecc1`, not the unpublished Mail facade.

The final QA pair has not run on Android. The newsletter fixture guide records its
original pre-build state; the exact final build receipt above supersedes that build
status only. Actual WebView rendering, optimized open/swipe timings, live image
loading and broader physical accessibility still require authorized device evidence.
No device activity, real mail send, provider access or account migration occurred in
this increment. These checks and builds do not establish whole-app readiness.

[Original upload failure receipts](/workspace/verification/c162/cm-2047e5f/transfer-blocker-receipts.json)
· [Publication dependency receipt](/workspace/verification/c164/delivery-dependencies.json)
· [Prepared newsletter device fixture](/workspace/verification/c165/newsletter-android-plan/README.md)
