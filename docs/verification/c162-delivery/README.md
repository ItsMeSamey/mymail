# C162 optimized delivery

Email `fe5814413678883e88b87b328627107227cc86e1` was published on main, built in the cloud from clean tree `7ce6c044d0154ae87ddfea1dcb00bd84947f8b04`, and installed in place on CM. The build used shared UI `ddf2ae1941185b73bec8901d6e6a9d2eba4f7a7a`. [Shared UI input manifest](https://github.com/ItsMeSamey/email/blob/fe5814413678883e88b87b328627107227cc86e1/third_party/native-ui/source.json)

This increment includes the retained reader and theme changes, native sheet and floating window materials, lazy reader actions and unsigned disclosure, and the reader’s dark-paper correction. Layout-only authored HTML keeps readable implicit ink. Eligible white paper follows the dark reader background, and the tested authored color panel keeps its colors. Existing Export EML and notification defaults, and the offline backend for accounts already stored as demo, remain available in delivery.

## Artifact and update

| Artifact | Bytes | SHA-256 |
| --- | ---: | --- |
| Cloud unsigned delivery APK | 8,055,661 | `fb96854dc5f54e3aa0da20d99bfe2aa230c7b1a60d9a577cffe20fad89db36aa` |
| CM signed and independently read installed APK | 8,064,817 | `2d0c46d02391be83645b6753ce77b2da6901f3ca75d08d6441e3dc25d2cb42de` |
| Decoded ZIP payload | 743 entries | `bc50361ce0372b9455ec6810e8c47efeba6b1ed79d6c1925b5ebd8cfa9002479` |

The `fossDelivery` build used R8 full release mode with code optimization, minification and resource shrinking. Its effective configuration contains no global disable for optimization, shrinking or obfuscation and no visual fixture rules. The packaged DEX marker matches the archived mapping. Independent review verified the original binary names for AccountRemoverWorker, MailSyncWorker, SyncDebugWorker and McpOperationWorker, and the public MCP worker constructor taking `Context` and `WorkerParameters`.

Static checks passed for 16 KiB alignment, the launcher resource chain, dependency notices, the complete delivered flag catalog, and all 28 bundled offline mailbox entries. The effective manifest and its eight referenced XML resources match C161 after the expected change to nondebuggability. The existing package `app.smallthings.email.debug`, version `0.1.0` and code `4` are preserved.

CM signed with the existing certificate using APK signature schemes v2 and v3. The same-signer replacement and independent readback matched the signed APK and preserved the app ID, first-install timestamp, credential- and device-encrypted data-container identities, permission state and foreground. The check covered container identity. Account contents, message contents and provider credentials remained unexamined.

## Scoped verification

| Exact source | Host result |
| --- | --- |
| `fe58144` | 42 HTML sanitizer and five native HTML theme cases passed. |
| `7c24d81` | 24 native text palette cases passed after infrastructure recovery. |
| `0c641a6` | 19 native attachment and unsigned disclosure cases passed. The separate sanitizer suite passed 40 cases at this revision. |
| `1e5b4a8` | One delivery host case passed, exercising stored demo account selection and the bundled offline Inbox. |

On the separately signed, debuggable visual QA pair at `fe58144`, the dark and light authored-color captures passed the scoped contrast checks. The dark native and eligible paper backgrounds were black, light paper was white, and the explicitly colored panel retained its authored fill in both modes. The original PNGs and raster checks remain retained. The dark and fast-open runs matched the before-and-after foreground snapshots. The light run ended with a different foreground and the cause is undetermined. Its raster evidence applies to the owned QA window.

Three unprofiled plain-message fast opens submitted the selected body frame at 824.3, 298.2 and 308.0 ms. The same run verified the drawable body at 879.3, 329.3 and 337.9 ms. These are measurements of the debuggable synthetic QA app on CM. There is no controlled speed comparison or measurement of the installed optimized artifact. The separate ART attempt did not qualify because the independent PID witness failed. No trace file was collected.

The cloud retains the exact build and static audit under `c162-fe58144-optimized-delivery.9d6fbLxj` and `c162-fe58144-delivery-static.fcCHZQWM`. The original CM captures, timings, unqualified ART attempt, sign and install receipts, and independent readback are retained under `verification/c162/cm-fe58144-rendered/`. Earlier failures remain in their original evidence, including the first palette infrastructure failure, the initial delivery host task selection failure, and the stabilization attempts. [Earlier stabilization record](../c162-stabilization/README.md)

The later retained-reader warmup follow-up `9c0f057` and MCP and folder-settings source through `4ef2cca` were outside this delivered APK. Whole-app coverage, optimized runtime latency, broader physical interaction, spoken accessibility and private provider consent remain open.
