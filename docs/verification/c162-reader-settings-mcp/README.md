# C162 reader, settings and MCP follow-up

Email producer `5337d0eccc580c77dfde0e9bcd70c484a5291c2b`, tree `32c53dcb0c6b3e4cf779c02ac66fa0b7afed5869`, was published on main, installed in place on CM and independently read back. Its predecessor was `fe5814413678883e88b87b328627107227cc86e1`. [Previous delivery](../c162-delivery/README.md)

The follow-up defers spare WebView warmup while a reader remains in the other pane and creates the message-header attachment summary only when there are attachments to display. Focused checks cover the retained-reader warmup gate, absent summary, first mount and listener rebinding. There is no measured speedup from these changes yet.

MCP complete downloads are bound to the reviewed message identity. Remote searches are bound to the folder generation and report stale read-only results explicitly. Folder settings support revision-bound changes and opening the native folder-settings destination, with AndroidX dispatcher Back navigation and refresh after background changes. These source and host checks leave private provider operation and broader authenticated feature coverage open. [MCP tool reference](../../MCP_REFERENCE.md)

The shared UI pin is `342a6913542017bcfc642ab7484ccd180cb35b26`. The revised manifest independently matched all 1,224 cached input hashes. The delta from the previous `ddf2ae19` pin contains ten changed files and one credential-icon provenance addition. Email does not consume the changed credential group, gallery strip or Reverb control screen surfaces. [Exact follow-up input manifest](https://github.com/ItsMeSamey/email/blob/5337d0eccc580c77dfde0e9bcd70c484a5291c2b/third_party/native-ui/source.json)

## Scoped passing results

| Source | Selected checks |
| --- | --- |
| `5337d0e` | 11 native MCP navigation, 22 tool codec, six wire and one native launcher host case passed. |
| `cfd0dd3` | All 25 reader delayed-loading cases passed, including both attachment-summary regressions. |
| `f052449` | All nine store schema cases and two focused MCP remote search cases passed. The two new attachment-summary regressions failed before the implementation. |
| `c93c2e7` | Three POP3 download-state, 13 storage save, 12 storage update, 42 MCP backend, 12 folder-settings and one Settings reveal cases passed. The store schema suite had two fixture failures, retained separately below. |

At `5337d0e`, Android 35's native graphics backend drew the current adaptive launcher icon and its real Reverb grain plate. The 22 retained PNGs cover color, the packaged monochrome layer and a labeled themed-color simulation at 24, 32 and 48 px in light and dark configurations, plus four 108 px layer diagnostics. The fixture verifies matching framework paths for the color and monochrome composites, and the independent image review requested no artwork change. This is host rendering of the actual drawable chain. OEM launcher appearance remains pending.

## Retained failures and recoveries

- At `f4e8276`, one of two warmup cases found an unexpected spare renderer while the split reader remained attached. Settings search failed during fixture cleanup. At `997eac5`, both warmup cases passed and the Settings fixture could report its original failure. It then encountered an unavailable native runtime and, on the cache recovery, a pending-layout assumption exceeded by the host. The revised Settings traversal passed as a selected case at `c93c2e7`.
- The broader `4ef2cca` run retained an incorrect POP3 module filter, Kotlin fixture compile errors in storage, one MCP mock-verification failure, and a Settings animation loop. The Settings worker was terminated, so its incomplete result was not accepted and folder settings did not finish in that lane. The corrected selections and fixture clocks produced the passing POP3, storage save/update, MCP, folder-settings and search results at `c93c2e7`.
- The original schema fixtures at `c93c2e7` failed the fresh setup and prior-current-schema comparison. The nine-case fixture recovery at `f052449` passed. The original XML summaries and lane failure remain retained.
- At `f052449`, both new attachment-summary assertions failed with the eager layout. All 25 reader cases passed at `cfd0dd3`. In the same lane, the first launcher measurement rejected a native monochrome composite because it counted its black backing as glyph coverage. The retained PNG showed the glyph and had the same alpha plane as the color icon at the same size. The recovered fixture measured white ink on Android's black backing, retained the raw composites and passed at `5337d0e`. The app artwork was unchanged.

## Physical QA on CM

The signed `5337d0e` visual target and companion assembled and passed identity, QA signer, network-permission and alignment checks. Their SHA-256 values are `85c54cec1c42244c48c58f87cdd833d92fce5a3fd1269727e51c570f7119da14` and `d2c80641a4df7eff3137613722480c6484196ee79f7b8286c69e094dfad64ec4`, respectively. The runs used separate offline fixtures and owned private windows.

| Owned route | Result |
| --- | --- |
| Plain reader fast-open | All three opens passed. The selected body frame submitted at 717.3, 262.7 and 268.9 ms. The drawable body was verified at 747.3, 283.0 and 302.2 ms. Foreground snapshots matched. These are unprofiled timings on debuggable QA. No comparative speedup or optimized runtime timing is established. |
| Account dropdown Back | The synthetic setting remained 25 while browsing 50, committed 50 on AndroidX dispatcher Back, and reopened at 50. The fixture restored 25 and foreground snapshots matched. |
| Dark plain text at 2× | The owned screenshot and witness recorded 200% WebView zoom, 33 px and 40 px ink gutters, no horizontal overflow, and a visible Star control that handled its action. Foreground snapshots matched. |
| Native folder settings | The fixture hit a missing test ABI method, `NavController.getCurrentBackStackEntry()`, before it qualified the route. Foreground snapshots matched. The fixture recovery remains pending. |
| Attachment recovery | The attachment-only dark frame shows both unavailable rows. The later frame failed the pixel-settle check with 6,072 unstable pixels in an 8 px right-edge strip. It produced no subsequent screenshot. External foreground changed across the run, and its cause is undetermined. Full recovery remains pending. |

The dark 2× PNG has SHA-256 `dc3562f8cdd3715fa7615401201eab78d0ba13e5ec4defe857939631e30f6966`. The partial attachment-only PNG has SHA-256 `7df79bc6260de15ea4ed94103eef1fc90de79a58bafa92801d369531fe6281fd`. Originals, route receipts, signing and installation receipts, and independent readback are retained under `verification/c162/cm-5337d0e/`.

## Optimized delivery

The exact `fossDelivery` build passed from the published source. The unsigned APK is 8,073,033 bytes, SHA-256 `c60bde2993cfe72faa0a57cb7eb6cd88fbf5521261e3338272040a945f475f9f`. Its package and version remain `app.smallthings.email.debug`, `0.1.0`, code `4`, with debuggability disabled. The static checks confirmed preserved manifest and referenced XML policy against `fe58144`, the delivered flag catalog and all 28 offline demo mailbox entries, launcher resources, dependency notices, and 16 KiB alignment. Release R8 output matches the archived mapping and retains all four persisted worker names and the public MCP constructor.

| Delivery evidence | Result |
| --- | --- |
| Exact cloud build, unsigned APK and static audits | Passed. |
| CM signed and independently read installed APK | 8,081,257 bytes, SHA-256 `c7904da968953323e2d3e33fb118361e95feb7adc8cbd79d16b4ea0129a5584b`. |
| Decoded ZIP payload | 744 entries, SHA-256 `f78a60b9d1aad0d65cef60612fba91d33e38e4429c3bcc78a0ef5db24ef9da28`. |

CM signed with the existing certificate using APK signature schemes v2 and v3 and preserved the decoded ZIP payload. The guarded update and independent readback matched the installed bytes and showed the existing package, version, certificate, app ID, first-install timestamp, data-container identities and permission state preserved. Foreground snapshots matched across signing and installation. The independent readback verified installed identity against the install receipt. Account contents, messages and provider credentials remained unexamined.

## Retained evidence

Cloud build receipts remain in `verification/final-local-email/` under `c162-folder-navigation-and-icon-recovery.ihAXPukB`, `c162-lazy-summary-and-native-icon.104neGeq`, `c162-reader-summary-baseline.mvA6M8jr`, `c162-ui-mcp-recovery.v8vc4cRh` and `c162-mcp-folder-download-search.QXsI9hez`. Host summaries and XML are retained in the corresponding `verification/c162/` revision directories. The native launcher PNGs, geometry and checksum map are under `verification/c162/native-icon-5337d0e/`. The original failed icon analysis is under `verification/c162/native-icon-cfd0dd3/`.

The QA build and paired APKs are under `c162-reader-settings-qa.3YgXQVA6`. The optimized build, staged APK and R8 archive are under `c162-5337d0e-optimized-delivery.ek3MHscb`. The exact static audit is under `c162-5337d0e-delivery-static/verified.0MxGsyhh`. The later reader pane candidate `4183146` was outside this delivery. Broader reader and settings interactions, optimized runtime measurements, private-provider behavior, spoken accessibility and whole-app qualification remain open.

## Later reader candidate

At `f627527`, three participant-layout checks produced two failures: eager constraint snapshots and narrow-layout opacity reset from 0.42 to 1.0. At `4183146`, all three passed, including physical trailing-edge assertions in LTR and RTL. The same lane could not run the 25 native reader checks because temporary storage filled; its failure reports remain. After rotating reproducible build outputs, all 25 passed on unchanged `4183146`. The candidate also repairs the folder fixture ABI assumptions and waits for scrollbar fade before strict attachment captures; their device recovery is still pending.

A separate `5337d0e` ART attempt verified the owned process identity and closed its isolated display with unchanged foreground. Profiler startup consumed 2.410 seconds of the 2.750-second capture limit. The timed-out capture was discarded and not exported; it provides no accepted call-stack profile.

The next candidate pins shared UI `2157cd709499b520e933ae250aa97134bf93300f`, the public main revision observed at 19:36 UTC on 26 November 2026. All 1,224 file hashes matched the exact prepared checkout. Six graphics files changed, including reconstructible hidden-view caches and texture-publication recovery. Email has no process-wide grain-release callback; no such memory saving or measured resume improvement is claimed. This pin is outside the installed `5337d0e` artifact until separately built, qualified and delivered.
