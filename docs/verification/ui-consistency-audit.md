# Email UI consistency audit

Email remains **0.1.0**, version code **4**. The optimized APK built from Candidate 10, commit `9bd8a698c7671e2bae5eceba512c1aff0daca4e4`, tree `73b5023bfbead911f23a9cc3a5b93934eab7de2a`, was signed and installed on CM. Its production and AndroidTest sources match C9, which completed device verification.

## Changes

- Compose keeps Subject and recipients in native joined fields, removes the stray body underline, and gives quote and attachment controls room. A long Subject remains a single line and scrolls horizontally with the selection. Narrow toolbar actions give the Compose title room. Draft restoration, recipient filtering, and Save and Discard retain their existing owners.
- Drawer rows adapt their height and indentation to available width. Large badges can wrap below a narrow label without shrinking the expander target. The drawer stays within the measured viewport. Narrow reader headers reflow actions below their metadata and refresh recipients when message content changes.
- Reader attachment progress, downloaded presentation, and document request ownership track the current attachment and message. Loading another page revokes stale remote-image and attachment actions.
- Settings use shared native rows, menus and editor fields across identities, folder lists, and account settings. Manage identities separates a readable title and address, preserves source choice identity while filtering, and keeps a disabled stored signature during unrelated edits. Special Folders distinguishes loading from failure and supports one explicit in-flight retry. Account composition defaults reject an invalid sender before saving. Notification action dragging leaves gesture interception to RecyclerView's drag helper.
- Setup uses shared page and toolbar recipes for manual forms, server choices, save and validation feedback, and browser waiting views. Protocol labels inherit layout direction without repeating their layout callback. Backup import uses native grouped rows and distinct result states. Existing account, authentication, import/export and backup contracts remain in use.
- Avatar, account removal, encryption, Agent access, notification action ordering, and open-to-read behavior were reviewed in their existing routes. No production connection grant or personal mailbox was used to verify the changes.
- The modal audit followed actual window and content ownership. Reader context actions use the shared anchored menu. Recipient popups share surfaces and interaction styling while preserving keyboard completion. Native archive setup, import credential and certificate sheets, QR permission feedback, app-owned confirmations and the MCP sheets share typography, status, spacing and action roles. Close controls and adaptive footers use common recipes across the affected settings and Compose sheets. C7 routes the reachable Account Name row through a native sheet while retaining validation, draft and persistence. The [modal inventory](ui-modal-coverage.md) records source-level coverage and exact physical evidence for individual states.

## Revision and evidence boundaries

| Revision | Evidence |
| --- | --- |
| `85a216f64d290d7a1282e558d19c8e4c35cb9791` | Historical visual APK reference and previous installed optimized build. The guarded baseline Compose run used this APK with the newer test harness. Its post-capture failure leaves diagnostic frames only. |
| `51cc61e8f94c84debf32cfc911732b59c099c0af`, tree `856fac6c3b4e4c7498a1735d640158ae30cccc64` | Broad physical sweep with real activity routes and a separately labeled renderer subset. The first Compose candidate also produced diagnostic frames before its invocation failed. Baseline and candidate app identity are distinguished by APK hash. |
| `33d1dc2aadd8baccf244ae5ba510961d6e970f70`, tree `6150b18f07bbd80825d671d92672abf4b9a6891e` | App assembly stopped on an unresolved non-transitive Retry icon resource. The separate MCP self-target fixture built and completed five of six physical runs. One configuration assertion failed and yielded no accepted screenshot. No full app APK was tested at this revision. |
| `c12d052bc5cff6d66b6b5988400665c3d7d5a56a`, tree `f2a453cb06915b86196a3ca251fe417de593dcb7` | Production Kotlin compiled. Isolated AndroidTest compilation stopped because the TokenCompleteTextView type was absent from its compile classpath. The separate MCP self-target fixture again passed five of six runs. The large approval inputs completed before the final assertion compared process-global resources on the wrong display. That invocation failed. |
| `e69acf8143248d402745e316e534b7d21c60e791`, tree `78c6687ccd6d6e0f3bc0ee417a2783379a56c22a` | The isolated app and AndroidTest ran on device. Compose, import, setup, actual server edit forms and identity checks passed. Home and reader invocations failed in drawer measurement. Notification reorder timed out after handle input. Separate server-selector attempts failed, and the independent MCP large approval test failed its final display dimensions assertion. See the coverage ledger for retained failures. |
| `3b5e87484898bb53f1c92cc04e271eeb3576fdb7`, tree `28bb232f5fba1b8aeb153c3f3cf307d0d4cde195` | Visual app and test APK built. Exact C5 devices passed 39 of 41 indexed attempts with 61 PNGs, including standard and 224dp narrow Home/drawer/reader, Compose fields, real notification drag and restore, folder no-match and clear, server selectors and the separate MCP large-font approval. The 224dp Compose title remained truncated until C6. Two transient motion capture attempts failed on frame timing. Focused host summary records 77 passes and six failures. |
| `75aaa0f9784b963bed1e479919535fb79ebdc17a`, tree `7258f19db467dff034217b46816aec7a510c5a1d` | Visual app, app AndroidTest and separate MCP fixture assembled, exit 0 in 8m 11s. All 39 indexed physical invocations passed, including 33 app and six MCP runs, with 74 PNGs. The focused JVM run ended after an Archive fixture interruption, with 88 passes, two failures and one interrupted case recorded. |
| `4f79fa28f059019c1179055529f2a31abcdbc6c1`, tree `fea6f1c7cd08660f32f540d292bfa9b96969148c` | Account Name native sheet and real-route fixture. This revision did not receive a standalone build. |
| `a3f89d3c6ab102e0672bd68b1ddf32d313ada10b`, tree `bf961f69b7afe7124c4e42a1af4257fce34eaee5` | Includes the Account Name migration, two localized Archive string corrections and updated drawer, native-menu and MCP fixtures. This revision did not receive a standalone build. |
| `2c9e00595d780fe3e2d8010d92ba253767b708ed`, tree `d35ec2d8f2a99ae0d21441cc660f7b258984654b` | Corrects the Archive motion test clock. App, app AndroidTest and independent MCP test APK assembled, exit 0 in 1m 36s. All 10 targeted device runs passed, producing 21 PNGs. Focused JVM recorded 14 passes and three fixture failures. |
| `9bd8a698c7671e2bae5eceba512c1aff0daca4e4`, tree `73b5023bfbead911f23a9cc3a5b93934eab7de2a` | Corrects drawer typography and Account Name host fixtures in two test files. Production and AndroidTest sources match C9. Optimized build and artifact checks passed, signed APK installed, DC fixtures cleaned up. Two targeted host cases passed. One recreation case was interrupted. |
| `70802b51f2bcc66f9bd8ae967f3be2eac3ff1f4f` | Account Name host clock adjustment. Both cases failed at native window setup before the main assertions. Production and AndroidTest sources match C10. |
| `a1c5ff9a86b112bd66d86e6e37d934f06a221167`, tree `7fbb9a1993d7f15f5e327c21c77d054cd22f22d0` | C12 advances the paused host clock in bounded 16ms steps. Validation and persistence passed. Recreation failed at Robolectric's synchronous focus dispatch before the new window attached. |
| `fd33ad28b2f0ccc0d2cea4e4fba6f3022c0023ca`, tree `492061e642312ee8b37b51aa4130951f43d3ecbf` | C13 reconstructs the test Activity from its saved state and waits for window attachment before sending focus. Both Account Name cases passed in 57s, exit 0. |

### Candidate 4 focused JVM results

The sealed result records **121 cases across completed module tasks**, with **89 passes, 32 failures, zero errors and zero skips**. The partial and blocked tasks below are tracked separately. The result summary SHA-256 is `2e14170d5fd34496d99763ec4f65a21ce1ebbd050fc26010e63e9ec8d4e07867`.

| Module | Recorded result |
| --- | --- |
| Account edit | 2 passed. |
| Account server validation | 5 passed, 1 failed. |
| Drawer | 11 passed, 27 failed. The passing cases include all nine folder projection tests. |
| Legacy core | 29 passed. |
| Legacy UI | 42 passed, 4 signature-visibility failures. The Special Folders retry, sender validation, reader document and attachment checks passed. |
| Account server settings | Worker interrupted. Partial XML contains two named passing cases and a class-method entry. Full module completion is unverified. |
| Onboarding permissions | Worker interrupted during fixture animation. Partial XML has six entries, including one skip. Full module completion is unverified. |
| QR migration | Test compilation blocked before execution by the missing Robolectric test dependency. |

Detailed Activity, renderer, JVM, source and external boundaries are in the [route coverage ledger](ui-audit-coverage.md).

### Candidate 5 focused JVM results

The sealed summary records **83 cases**, with **77 passes, six failures, zero errors and zero skips**. The summary SHA-256 is `ddefcdbe758ae72f04f0f6ddf57cf34438977955be59f150f6916968cd754f27`.

| Module | Recorded result |
| --- | --- |
| Account server settings and validation | 4 and 6 passed. |
| QR migration and onboarding permissions | 10 and 7 passed. |
| Drawer | 34 passed and 4 failed. Badge and projection cases passed. |
| Legacy UI | 16 passed and 2 failed. Notification reorder controller and drawer layout passed. The remaining failures are one signature visibility and one native menu assertion. |

### Candidate 6 focused JVM results

The focused JVM run exited 1 after 13m 03s. The sealed summary lists **91 recorded cases**, with **88 passes**, **two failures** and **one interrupted case** reported by the runner as skipped. Its SHA-256 is `5723f52e9874799439db5f38fa48f486a913b4250566a388b87c5a518584a1eb`.

| Module | Recorded result |
| --- | --- |
| Legacy UI | 37 of 38 passed. Signature visibility 9 of 9, recipient token layout 4 of 4, reader context actions 5 of 5, vibration 6 of 6, recipient editor layout 8 of 8 and native-menu contract 5 of 6. C8 corrects the font fixture. |
| Drawer | 37 of 38 passed. C8 corrects the viewport fixture. The C6 physical narrow drawer and Compose runs passed. |
| Archive setup | Two tests passed and one was interrupted while the fixture clock stalled. Remaining motion cases and the effect-delivery class did not execute. C9 updates the test clock. |
| Avatar session, server fields and import host | 4, 7 and 1 passed, respectively. |

### Candidate 9 focused JVM results

The focused run exited 1 after 2m 51s. The sealed summary records **14 passes and three failures among 17 cases**, with zero errors and zero skips. The summary SHA-256 is `2e7e31b55451aac07aa051ef8326f9aa5eb2029cdd53cd344139d2c877025265`.

- The native-graphics Compose case, 11 Archive motion cases and two Archive effect-delivery cases passed.
- One drawer typography case and two Account Name cases failed. C10 corrects the drawer font fixture, waits for the posted Account Name dismissal callback, and reapplies the fixture theme on recreation. The C9 Account Name route passed on device at both widths.

### Account Name focused JVM follow-ups

C10 passed the deep-folder typography case and the Account Name validation, length, Cancel and Save case. The Account Name recreation case was interrupted after a stalled Robolectric frame clock. The C10 partial summary SHA-256 is `4489d6a4e83f427e0f190782c53d8b5ffa56d519923d6b005ddc466d606fc539`. C11's two Account Name cases failed at native window attachment. Its summary SHA-256 is `2da46cb1568d9b8a255649a1cba6f1c00b806bd9c7a622ed7f5007324a7c98ab`. C12 passed validation and persistence and failed at recreated window focus. Its summary SHA-256 is `cbf6a9262dc934e755796a118f39f0c793eb906952d75323fb6a090274f0c74b`.

C13 passed both targeted Account Name cases, with zero failures, errors or skips. The fixture saved the Activity state, created a separate editor from the saved state, and verified the draft and selection without persisting the unconfirmed name. The summary SHA-256 is `5d231eae1750814e71aac2035afa93b4ea2baccc96dff780addc129b9384e2cd`.

### Synthetic reader timing

The isolated fixture measures a local tap to a visible Subject and then a confirmed drawable body. Each run uses one process and three opens of fixed synthetic content. These timings apply to this fixture, device and content.

| Revision | Tap to visible Subject, ms | Tap to drawable body, ms |
| --- | --- | --- |
| Historical reference | 765, 441, 449 | 947, 476, 483 |
| C5 | 592, 438, 426 | 754, 472, 459 |
| C6 | 580, 440, 437 | 739, 474, 471 |
| C9 | 599, 442, 435 | 754, 477, 468 |

### Candidate 6 visual and instrumentation artifacts

The app, its AndroidTest and independent MCP test APK assembled from the C6 commit. The 33 app runs included real Compose fields and recipient popups, draft prompt, Home/drawer/reader, account/avatar/remove and folder confirmations, quote editor, and archive setup. The production reader WebView renderer opened and dismissed the shared link-action menu on a private display. The setup renderers exercised folder options, certificate details and one/two blank credential fields. The independent MCP fixture exercised six policy, selection and review invocations. Diagnostic frames from earlier failed builds remain in the device index.

| Artifact | Bytes | SHA-256 |
| --- | ---: | --- |
| Isolated visual app | 60,260,840 | `27924e7462f15f983287c5cb79f70fa24161a933344a8fefffd9d4cd251ee89c` |
| Isolated AndroidTest | 10,350,488 | `204db852710d2d711318796f7c8b2e8157bc06ed0c4655116b9b1760c04d4e7f` |
| MCP self-target instrumentation | 33,511,211 | `545a83ec4a3c673879ca69384b635a7f8adaf2425375d02c33d16ed47087f6bf` |

## Build, installation and verification

| Scope | Result |
| --- | --- |
| Isolated application assembly | **Passed, C9**. App, app AndroidTest and independent MCP fixture assembled in 1m 36s, exit 0. C10 has the same production and AndroidTest source. |
| Optimized FOSS debug assembly | **Passed, C10**. Exit 0 in 2m 43s. The unsigned APK is 29,958 bytes larger than the prior optimized reference. |
| Focused JVM cases | **Targeted follow-ups passed**. C10 deep-folder typography and C13 Account Name validation and saved-state cases passed. The earlier failed and interrupted runs remain in the revision record. |
| Packaged artifact checks | **Passed, C10**. Verified manifest identity, OAuth callbacks, private MCP activities, eight retained constructor checks, three additional native XML constructors, public Account Name fragment restoration constructor, five serialization compatibility contracts and Archive labels in British English and Greek. ZIP audit found zero unclassified gaps. |
| Physical Email app | **Passed, C9**. Nine app invocations passed. Compose, Archive setup and Account Name were exercised at 224 and 360dp. Drawer and reader opened successfully. Account Name showed blank-input validation, preserved the original synthetic profile after Cancel, saved a replacement name and restored the original by reopening the editor. Both widths show the title, close, validation and buttons without overlap. The editable name stays single line and scrolls horizontally. |
| Synthetic reader timing | **Passed, C9**. Three settled-body trials, reported above. |
| Physical MCP fixture | **Passed, C9**. The independent operation-review footer fixture verified full action targets. C6 supplies the broader isolated policy and approval results. |
| Personal installation | **Passed, C10**. In-place update of `app.smallthings.email.debug` on CM. Version 0.1.0, code 4, UID 10605, first install timestamp 2026-11-23 06:37:19, CE and DE directory identities 1376577 and 1376448, and signing certificate were preserved. APK Signature Scheme v3 verified. The app was not foreground at the pre-install and post-install checks and was not launched for QA. The raw CM focus fingerprint changed. CM focus preservation is unverified. |
| Isolated fixture cleanup | **Passed**. All three owned QA packages were removed from DC and checked absent. DC focus was preserved. |
| Source lineage | This documentation commit follows C13, `fd33ad28b2f0ccc0d2cea4e4fba6f3022c0023ca`. The installed artifact is from C10. C11 through C13 contain host fixture changes only. |

| Artifact | Bytes | SHA-256 |
| --- | ---: | --- |
| Optimized FOSS debug, unsigned, C10 | 13,175,570 | `a44a4d86f7ef6b09b7e672a6ae043600fc8a38c425599aca174d3b661b9a7e96` |
| Optimized FOSS debug, signed and installed, C10 | 13,247,533 | `cdfd698800b31cd393bfc812651a908586c3352b94f178b5c9be27d4146ce76a` |
| Optimized R8 mapping, C10 | 65,644,784 | `ae222043942c1bd2d9322ddf0b8221da44615ab568f0ff748b6c7dfbdab5024d` |
| Isolated visual app, C9 | 60,260,804 | `d9f89c9ce4e49dafab28c3cfd2a45ee8c09b3849eed24a28a7d55edda022d50b` |
| Isolated AndroidTest, C9 | 10,350,452 | `376e340ed5b23500c621b87a54d96d33a9b7bad2c7bd11d7ca51f44c47866635` |
| MCP self-target instrumentation, C9 | 33,511,211 | `8fdb2abc0789b54078246100457d4f64de1065a2eae055a98717e381dfa36ad7` |
| Validation manifest, `validation-manifest-ui-audit-fd33ad28b2f0.json` | 21,786 | `d998f614e8f5cc4bd6841fcef2db7398d3615aae2d20783585952fedba718b46` |
| Device evidence archive before fixture cleanup | 148,036,796 | `1fabac41cd1efbf1fcbe439cecbc92fcc6482f99cdd8c70de03b3d3a70eadfc9` |
| Final device evidence archive, 1,344 files | 148,037,805 | `64145f4a8b7076316fd5e6e1e7a46bb71efb6b8500fcb0a777dc238d2a2dda2e` |
| CM installation receipt | 2,701 | `20de69fa26061b85773899fbb3537f06e0e71bf241fd4171392112cf044e698b` |
| DC QA cleanup receipt | 636 | `e77427169107c65782c0ae524e20f9673480e5e5275f123aa9c7be9f907ab0a0` |

The installed signing certificate SHA-256 is `2bf6936539754cf9c4454feaae31c6d89907cfb53fb2541dc74f837176f92987`.

## Scope and limitations

The physical checks use synthetic mail and a private display on the DC-connected Android 16 device. Its existing accessibility color inversion remains enabled, so these frames do not establish normal light-mode pixels. Window metadata records actual dimensions and font scale. Evidence is limited to the fixtures and states in the ledger. No successful live provider authentication, camera use, real mail send, personal mailbox action, external launcher modification, or production grant change is part of this audit.

Attachment Cancel closes the reader progress window and drops the pending open or save action. A transport already fetching a part can still complete and populate the local cache. Document request recovery applies to the Android Create Document route for individual attachment saves and message export. Save all uses the separate Open Document Tree route and the current reader context.

Earlier installed results, avatar and Agent checks, and reader timing remain attached to the [account settings verification](account-settings-avatar-access.md) and [menu, search and reader verification](menu-search-reader.md).
