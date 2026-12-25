# Current verification increment

<a id="native-home-release-f4d748dc"></a>

## Settings home, Inbox row index, sync and reader contrast, December 5, 2026

Mail `f4d748dc` seals 37 native components and 103 JNI exports from `cc448e89`, SDK `cba8f0c6` and engine `5e92e230`. The normal producer built Linux x86_64 and all four Android ABIs at API 28, with 16 KiB ELF load alignment. The consumer regenerated 107 binding and notice files and read back four identical JNI libraries. The reader uses the `094e0864` qualified AAR, SHA-256 `b1b7819b59696a378db8d7ff9beddb4569ad7fe9e8abf95902c4429b755fb02e`. [Source, sealed libraries and host routes](../../../custody/settings-home-port-dec05/combined/qualified.json)

| Route | Observed behavior and measurement scope |
| --- | --- |
| Settings home | The portable SDK supplies ordered actions, account identities and move destinations. Android owns localized labels, shared views, navigation and the account store. Real mounted Settings compared at 320 dp against `094e0864` in light English and dark Arabic RTL at 2× font scale. All six General, Accounts and Backup images matched pixel for pixel. Four move cases and an actual account-order commit and fresh-manager readback passed, including an unfinished account and a stale reorder. In 18 warmed host name changes per build, median current-thread CPU rose from 6.16 to 8.85 ms and managed allocation from 52,336 to 54,248 bytes. The adapter refreshes every row. A separate proposed change limits rebinding for name and address updates. [Frames and raw samples](../../../custody/settings-home-port-dec05/home-presentation.json) |
| Folder editor | At 2× Arabic RTL, the collapsed destination previously accepted an accessibility click and opened its dropdown while only 3 of 264 pixels were visible. The corrected owner rejects hidden actions, raw clicks and focus. The settled expanded and modal frames matched the previous release. [Controls and captures](../../../custody/folder-combined-mount-dec05/receipt.json) |
| Inbox row index | The ordinary adapter verified current row identity, membership, duplicates, footer/banner rows and a superseded asynchronous diff. The first host replay stopped at the Android SDK `Observable` stub. Restoring the previous host `Observable` and `Bundle` fixtures reached the combined JNI library and passed. For rotating 8, 256 and 2,048 rows, median CPU changed from 3.92 to 5.67 µs, 18.62 to 24.50 µs and 117.61 to 92.43 µs. With 2,048 aligned rows and one flag change, CPU fell from 88.3 to 15.3 µs. The separate 2,048-row full shuffle rose from 48.1 to 50.9 ms. Java allocation fell in each rotating case. Counting the JNI copy adds a net 96 bytes at eight rows and saves 6,052 and 106,460 bytes at the larger sizes. [Inbox timing and allocation](../../../custody/settings-home-port-dec05/combined/inbox-rotating-workloads.json) · [Original and repaired fixture](../../../custody/settings-home-port-dec05/combined/host-validation.json) |
| IMAP and POP3 | All 32 public sync-entry tests passed against the combined JNI. The host poll fixture covered 16, 512 and 4,096 messages, with changed and unchanged states. For 4,096 changed messages, IMAP issued 5,853 → 1,766 queries, used 14.43 → 10.56 ms CPU and allocated 4,827,880 → 2,385,144 Java bytes. POP3 issued 7,169 → 10 queries, used 11.51 → 4.96 ms and allocated 4,638,288 → 1,507,072 Java bytes. SQLite peak above the initial allowance increased by 11,352 bytes on IMAP and 22,272 bytes on POP3. The figures measure complete synthetic polls on the host. [All protocols, sizes and change mixes](../../../custody/download-plan-dec05/measurement.json) |
| Reader CSS contrast | The combined JNI produced identical ordered results for 67,690 declarations, passed five contrast tests and reproduced all 12 plain, Vercel and Exa appearance projections. Across warm newsletter pairs, full-path CPU ranged from 1.6% faster to 0.9% slower. Affected Vercel projections allocated about 14–17 KB less and matched Exa about 30 KB less. On cold matched-dark first open, the three fresh JVMs per arm measured 252.61 → 214.56 ms for plain, 300.47 → 274.35 ms for Vercel and 299.53 → 335.43 ms for Exa. The candidate separately loaded its host bridge and allocated about 0.25–0.29 MB more, including on the untouched plain case. Android process-start cost remains open. [Paired warm observations](../../../custody/reader-theme-port-dec05/paired.json) · [Cold controls](../../../custody/reader-theme-port-dec05/process-cold.json) |

Both unsigned delivery APKs passed ordinary resource processing, R8, release lint and packaging. They contain the same 631 non-native entries. The actual optimized DEX passed 19 existing route and contract checks. Its seven new JNI methods matched their signatures, access and ELF exports. Eight mapped paths reached those calls from Settings, the message list, IMAP and POP3 sync, and the newsletter theme. [Existing DEX checks](../../../custody/rollup-route-qa-dec05/f4d748dc219fef84b8f6d3e259ea8e5a2f7b3eb4/dex-routes.json) · [Seven new JNI callsites](../../../custody/settings-home-port-dec05/optimized-calls.json)

**Physical Android QA.** Five of six selectors passed on the RD/DC handset using isolated synthetic fixtures. Both runs used the same debug-signed app (`app.smallthings.email.nativeqa`) and instrumentation (`app.smallthings.email.nativeqa.test`), built from `f4d748dc` with test overlay `8682580f`. The package check verified their authorities, permissions and common signing certificate, SHA-256 `0a25ab6c4288d795e4d8a8999b06f024c2a557ac68077e235fd6d066f211eafe`. [QA package receipt](../../../custody/android-rollup-nativeqa-dec05/f4d748dc219fef84b8f6d3e259ea8e5a2f7b3eb4/verified.json) · [APK digests](#cloud-apks-december-5)

| Selector | Physical result |
| --- | --- |
| Inbox tap and sibling swipe | Passed. Tapping a plain-text message and swiping to its HTML sibling drew the expected body text. The sibling exposed the blocked-images action and the account retained its “never show pictures” setting. |
| Manage folders | Passed. The keyboard-selected Drafts destination persisted after reopening. The second account, which had the same numeric folder ID, kept its own assignment. |
| Anchored menu | Passed. The current option appeared first. Selecting the alternative delivered one selection, and activating the footer on reopening delivered one command. |
| Reader header | Passed. At 180 dp the date stacked below the recipients and the accessibility node exposed the overflow count. At 800 dp the date shared the row and all recipient names were accessible. |
| Onboarding | Passed. The local email input survived activity recreation, and Back returned to Welcome. |
| Server forms | Failed at line 204. The incoming form passed grouping, namespace toggle, validation focus and accessible error checks. Selecting no SMTP authentication hid the username and password editors, but their enclosing group remained `VISIBLE` (0) where the test expected `GONE` (8). Outgoing submission, focus transfer, accessibility error and visible error text checks were never reached. Test correction `8694a906c` expects the optional client-certificate field in this group under TLS, then checks that the group disappears after switching to cleartext. Its physical rerun remains open. |

The reader measured **263.419 ms** for the tap and **300.255 ms** for the swipe, one sample each. Time ran from the start of synthetic input to the first `OnDraw` with the expected laid-out body glyph inside the visible view. Both samples exceeded the 100 ms target. The script requests a 45 ms sleep between tap events and ten 16 ms sleeps during the swipe. The draw listener can fire mid-gesture, so subtracting all requested sleeps would give an unreliable estimate of rendering time. Physical Vercel newsletter layout and gesture timing still need separate qualification. Display presentation, repeated cold and warm timings, a matched performance baseline and pixel parity remain unmeasured. Both runs recorded zero captures and reported restoring the prior foreground window. [Reader and folder results](../../../custody/android-rollup-nativeqa-dec05/f4d748dc219fef84b8f6d3e259ea8e5a2f7b3eb4/physical-reader-folder.json) · [Other four selector results](../../../custody/android-rollup-nativeqa-dec05/f4d748dc219fef84b8f6d3e259ea8e5a2f7b3eb4/physical-additional.json)

CM staged the unsigned ARM64 APK in Termux and independently matched all 9,756,766 bytes by SHA-256. Signing and in-place installation remain open. [CM staging receipt](../../../custody/android-settings-release-dec05/f4d748dc219fef84b8f6d3e259ea8e5a2f7b3eb4/cm-arm64-stage.json)

Against `094e0864`, ARM64 grew by 30,948 bytes and universal by 128,020 bytes. The UI and backend libraries accounted for 28,504 and 126,336 bytes respectively. Compressed DEX grew by 1,422 bytes in both. The renderer libraries and notices matched the previous release. [Package verification](../../../custody/android-settings-release-dec05/f4d748dc219fef84b8f6d3e259ea8e5a2f7b3eb4/verified.json) · [Size attribution](../../../custody/settings-home-port-dec05/matched-apk-size.json)

Foreground contention was measured separately on Linux SQLite with production SQL. In a single-connection WAL simulation with 4,096 unchanged IMAP messages, median planning time fell from 18.72 to 3.65 ms while the concurrent Inbox query rose from 0.77 to 4.66 ms and a flag update from 1.41 to 4.88 ms. The unshipped `b415dfe6` trial uses Android’s public read-only transaction at API 35 and later for more than 500 UIDs. Its mocked API 28/34 dispatch retains the exclusive transaction. API 35/37 dispatch and nested-write handling passed. A single connection still serializes work. Physical Android contention, pool configuration and device timing remain open. [Contention fixture and follow-up scope](../../../custody/sync-contention-dec05/README.md)

<a id="combined-release-094e0864"></a>

## Reader, folder assignments and attachment streaming, December 5, 2026

Mail `094e0864` combines three native paths. The reader parses eligible projected HTML directly in Rust on layout misses and retains the Java compatibility path and existing Stylo cascade. The shared SDK supplies the folder editor’s role, field visibility, catalog status, retry projection and destination options. Android binds the views and persists account changes. The portable mail backend encodes complete RFC 2045 attachment lines in Rust. The output stream owns partial groups, flushing and sink errors. Mail `39f4f5eb9` pins the reader AAR and `a5a1ddb32` qualifies SDK `983e4cbd` and engine `cd4f20f8` on four ABIs. [Reader producers and host measurements](#direct-rust-reader-december-5) · [Runtime manifest](../../native/android-runtime/artifacts.json)

Resources, R8, release lint and ordinary APK packaging passed with identical runtime classpath inventories. Both APKs have the same 631 non-native entries and 16 KiB-aligned native payloads. The optimized DEX passed 19 checks with all 96 registered runtime methods. The reader’s direct result returns before Jsoup, and a null result enters the previous MailDom path. A cached layout matching width, height, density and theme reaches decode directly. Each mismatch reaches preparation. The package retains the JNI result constructor, font callback, both folder editor calls and MIME line encoding through both stored and temporary attachment bodies. `rollup-route-qa-dec05/094e0864df4dd4975bb9ad38c37d52d008582cff/dex-routes.json`

Against `e1523ecc`, the unsigned ARM64 APK grew by 594,292 bytes and universal by 2,177,728 bytes. CM independently read back the staged ARM64 APK and matched its complete size and digest. Signing, in-place installation, physical reader timing and handset qualification remain open. [APK files and hashes](#cloud-apks-december-5) · `android-rollup-release-dec05/094e0864df4dd4975bb9ad38c37d52d008582cff/{verified,cm-arm64-stage}.json`

<a id="direct-rust-reader-december-5"></a>

## Direct Rust reader front end, December 5, 2026

Mail `17c9050f3` builds the compact renderer tree directly from final, sanitized, themed UTF-8 HTML with html5ever 0.40.1. Android `2fa53d1c2` calls it on a layout miss. Previously every miss parsed the projected string with Jsoup, encoded the MailDom wire, copied it through JNI and decoded it into a Rust tree. Both paths use the same Stylo cascade, view encoder and Android view decoder. Unsupported direct input returns to the established Java path. The first host build failed on two ambiguous atom conversions. An explicit `&str` for attribute names and the interned `head` atom comparison fixed compilation. One Rust unit test and 21 integration tests passed. [Renderer](../../native/mail-renderer/README.md) · `direct-reader-host-build-dec05/records/{host-build.log,host-build-v1.log,host-tests-v1.log,fresh-baseline.json}`

Against `acd420f48`, all 52 host comparisons matched the complete view bytes and paragraph-flow hint or the same rich-renderer exception. The 26 sources ran at 360 × 800 light and 600 × 800 dark, density 1. Rust completed 42 directly, including all eight actual app projections of synthetic generated plaintext and authored HTML across theme and Original Colors. Exa- and Vercel-shaped newsletters, colored tables, RTL, nested styles, entities, links and image alternatives matched. Generated plaintext kept proportional styling and 16 CSS px on either side. A flush HTML body kept zero. Changing an authored table background or crossing a responsive breakpoint changed the output. Four ordinary formatted inputs used Java compatibility and six rich cases preserved their gradient, invisible-layout or rowspan rejection. All eight app projections also passed the shipping JNI boundary with host font metrics. `direct-reader-parity-dec05/{fixtures.json,comparison/result.json}` · `direct-reader-android-dec05/shipping.log`

The host A/B starts at the projected Java string and ends after `LayoutWire.prepare` and `decode`. It includes UTF-8 conversion, parsing, JNI input copy, cascade, wire encoding and Java view decoding. Warm figures are medians of 64 fresh layouts per arm across two reversed JVM/fixture orders. Allocation was profiled separately. The byte total sums Java thread allocations, Rust allocator requests including reallocations, and JNI input scratch requests.

| Projected input | Warm worker CPU, stock → direct (ms) | Requested bytes, stock → direct |
| --- | ---: | ---: |
| Short HTML | 0.123 → 0.045 | 17,957 → 14,369 |
| App-generated plain | 0.260 → 0.185 | 52,549 → 51,490 |
| App-projected authored | 0.253 → 0.173 | 52,222 → 42,575 |
| Flybuys-shaped table | 0.210 → 0.124 | 39,940 → 33,478 |
| Vercel invitation | 1.023 → 0.893 | 280,423 → 238,706 |
| Exa-shaped digest | 1.660 → 1.298 | 608,600 → 506,025 |
| Ordinary CRLF, delegated | 0.169 → 0.254 | 19,991 → 20,189 |

For Exa, Java allocated 204,768 → 46,072 B, Rust requested 389,705 → 444,976 B and the JNI input copy requested 14,127 → 14,977 B. CRLF pays for a declined native call and second input copy. In six longer, alternating process-order pairs, four favored the candidate. Median per-process CPU was 0.097 → 0.080 ms. Warm rich rejection took 0.101 → 0.131 ms for rowspan and 0.106 → 0.113 ms for gradient, ending at the exception.

In fresh JVMs, with the library already mapped and Jsoup primed on a separate document, first-layout median worker CPU was 11.04 → 11.57 ms for short HTML, 25.41 → 12.18 ms for Exa and 25.68 → 10.69 ms for Vercel (five runs per arm). With Jsoup uninitialized the Exa value was 107.35 → 23.60 ms. Upstream projection may already have initialized Jsoup. Retained wire decode and serialized record import plus decode invoked neither parser. Exa used 25,856 and 62,248 JVM bytes respectively in both arms. Disk lookup, upstream sanitation/projection, Android fonts, actual widget geometry, first-pixel latency, image display, print and accessibility-service behavior are outside these measurements. `direct-reader-parity-dec05/measurement/{summary.json,additional.json,crlf-pairs.json}`

Mail `39f4f5eb9` pins the four-ABI Android renderer AAR, SHA-256 `b1b7819b59696a378db8d7ff9beddb4569ad7fe9e8abf95902c4429b755fb02e`. The AAR grew by 710,975 bytes to 3,973,960 bytes. Its ARM64 ELF grew by 587,376 bytes to 2,454,984 bytes. ARM64, ARMv7, x86 and x86_64 each exported the direct-HTML and compatibility methods and had 16 KiB-aligned load segments. The combined release verified both production APKs. Android first-frame timing and physical rendering remain open. [Renderer producer pin](../../native/mail-renderer/qualified.json) · `direct-reader-host-build-dec05/records/sealed-android.json` · `direct-reader-distribution-dec05/candidate-artifacts.json`

<a id="portable-mail-cohort-e1523ecc"></a>

## Account setup, Inbox selection, compose quoting and anchored choices e1523ecc, December 5, 2026

Mail `725cc183` moved four production workflows to the portable runtime. Published `e1523ecc` rebuilt them with SDK `f8938603` and engine `c8c9a199`. The sealed runtime covers four Android ABIs and Linux x86_64. [SDK pin](../../native/android-runtime/source.json) · [Engine pin](../../native/android-runtime/engine.json) · [Registered ABI digests](../../native/android-runtime/artifacts.json) · `port-cohort-c8c9/{qualified,host-validation}.json`

| Workflow | Production responsibility and measured host tradeoff |
| --- | --- |
| Account setup | Rust supplies the route, Back and finish table and determines which authentication offers to keep using registration facts from Android. Filtering one server's offers went from 336 to 272 JVM bytes per call and 347 to 396 ns of thread CPU. Filtering both went from 416 to 352 bytes and 207.5 to 204 ns. `setup-graph-bde7/filter-trial/qualification.json` |
| Inbox contextual selection | Rust updates selected row IDs and grouped counts, validates restored mailbox identity and projects available actions. On 2,048 synthetic grouped rows, Select All plus toolbar projection went from 355 to 130 µs and 1,001,384 to 438,984 JVM bytes. Adapter-only Select All and clear went from 329,880 to 342,248 bytes. `inbox-selection-21017/{handoff.md,measurement.json}` |
| Compose quoting | Rust generates plain `PREFIX` quotes and computes HTML insertion offsets. The combined host run matched 17,920 UTF-16 outputs and offsets. At 128 lines, plain `PREFIX` went from 13.8 to 6.5 µs and 42,904 to 9,152 JVM bytes. HTML `PREFIX` went from 33.3 to 7.5 µs and 45,584 to 32,032 bytes. `HEADER` retains its existing builder after the native prototype cost more CPU for short bodies. `compose-quote-21017/{README.md,final-paired.txt}` |
| Anchored dropdowns | The shared SDK owns choice ordering, placement and input state. The host clipping and focus loop with six visible of 512 choices went from 396.59 to 11.75 ns per frame. A three-choice direction lookup went from 1.14 to 2.00 ns. These samples reported zero JVM allocation. `port-cohort-c8c9/host-dropdown.log` |

These synthetic JVM measurements cover the stated operations. Android latency and native heap use remain unmeasured.

Three mounted API 28 Robolectric tests exercised the production setup launcher and Inbox. Setup restored its nested route across recreation and a fresh launch from parcelled state. Back returned to Welcome. The Inbox showed single and bulk actions with one keyboard-focusable Back control that cleared selection. Selection survived recreation and a fresh launch from parcelled state. A fresh launch after UIDVALIDITY changed cleared stale selection. The corrected fixture passed and captured five frames after earlier attempts hit a pre-layout selector and a missing renderer class. `cohort-activity-dec05/receipt.json`

Both unsigned `FossDelivery` APKs passed resource, R8, lint, packaging and 16 KiB ZIP and ELF alignment checks. They share 631 identical non-native entries. The packaged DEX retained all 93 registered JNI declarations. R8 call-site evidence traced eight production paths to the seven added methods across the four workflows. [APK table](#cloud-apks-december-5) · `android-cohort-release/e1523ecce668d5b1eaef84c43a3520d2d6dac81b/{verified,production-dex-call-paths}.json`

From `bde7d643`, ARM64 grew by 13,160 bytes and universal by 42,300 bytes. Compressed DEX grew by 2,906 bytes in each APK. The native library payload grew by 9,704 bytes on ARM64 and 39,772 bytes on universal. `android-cohort-release/e1523ecce668d5b1eaef84c43a3520d2d6dac81b/size-comparison.json`

CM staged the unsigned `e1523ecc` ARM64 APK through Termux. Independent readback matched the cloud size and SHA-256. Signing and in-place installation remain open. [Latest verified personal installation](#installed-checkpoint-15fd461f) · `android-cohort-release/e1523ecce668d5b1eaef84c43a3520d2d6dac81b/cm-arm64-stage.json`

The isolated QA pair built at test-only `75344064` uses the `e1523ecc` production sources and native payloads. The debug-signed packages passed isolation checks and retained all four documented selectors, including anchored choices and local onboarding. Physical execution awaits an available foreground window. RD had an active device lease and CM had no verified instrumentation handback. No physical selectors ran. [Selectors](../../tools/qa/README.md) · `cohort-nativeqa-build/e1523ecce668d5b1eaef84c43a3520d2d6dac81b/{verified,device-admission-after-53664}.json`

<a id="storage-detail-release-bde7d643"></a>

## Storage category detail bde7d643, December 5, 2026

Mail `bde7d643` uses SDK `b17a24e0` for Storage category usage, list and item presentation. Seven scenarios mounted the production screen in API 28 Robolectric with a synthetic storage owner. All 19 frames matched `3c91bf54`, and the native matrix matched 7,328 usage, limit, list and action projections through JNI. [APK table](#cloud-apks-december-5) · `storage-detail-3c91/{qualified,mounted-comparison}.json` · `storage-detail-3c91/host-qualification.log`

Both unsigned `FossDelivery` APKs passed cloud verification. The universal APK matched all four registered Android ABI payloads. Optimized DEX retained 86 JNI declarations and callers for all three new Storage methods. The ARM64 and universal APKs grew by 2,048 and 2,496 bytes respectively from `3c91bf54`. `android-storage-detail-release/bde7d64304bcaff545b5f6ec4b3e87c2423ec825/{verified,delta-verification}.json`

CM staged the unsigned `bde7d643` ARM64 APK through Termux. Independent readback matched the cloud size and SHA-256. Signing, installation and physical Storage acceptance remain open. `android-storage-detail-release/bde7d64304bcaff545b5f6ec4b3e87c2423ec825/cm-arm64-stage.json`

<a id="portable-mail-release-3c91bf54"></a>

## Portable Mail release 3c91bf54, December 5, 2026

The Inbox preview and reader quote routes use Rust for text cleanup and section boundaries. Host checks matched 20,117 seeded comparisons and exercised nine synthetic cases through the production preview creator. Incoming and outgoing server forms use Rust for offline validation and port defaults. A pasted username with a line break now produces an accessible field error and can be corrected in place. The recovery matrix covered 2,400 setup submissions and a mounted API 28 host fixture verified correction and resubmission. `backend-preview-validation-7272/qualified.json` · `server-username-cc4d-qa/receipt.json`

The frozen native producer `2298fa28` matched SDK `0dc19b3a`, engine `a2b423e59` and the registered digests for all four Android ABI libraries. The unsigned optimized `FossDelivery` APKs passed resources, R8, lint, packaging and 16 KiB alignment checks. Optimized DEX retained all 83 JNI declarations and callers for the four new methods. Both resource tables retained the default username error. [Registered native digests](../../native/android-runtime/artifacts.json) · `backend-preview-validation-7272/qualified.json` · `android-preview-validation-release/3c91bf54de15edc815280dd4571c6ce4af0e54bb/{verified,delta-verification}.json`

<a id="cloud-apks-december-5"></a>

### Cloud APKs

| Mail source | Cloud APK | Bytes | SHA-256 | Private custody file |
| --- | --- | ---: | --- | --- |
| `f4d748dc` | Unsigned delivery ARM64 | 9,756,766 | `e00fac3cf6481a78c49cf0ffc9f7f77a1cfa64e73aeb3a4afa93e7aaabe80d39` | [APK](../../../custody/android-settings-release-dec05/f4d748dc219fef84b8f6d3e259ea8e5a2f7b3eb4/mail-f4d748dc2-arm64-v8a-foss-delivery-unsigned.apk) |
| `f4d748dc` | Unsigned delivery universal | 18,630,276 | `c43d0e7d2c358ee117fdb5b47ee466cacdec66eb3af76aa7247278e2ed13d3ea` | [APK](../../../custody/android-settings-release-dec05/f4d748dc219fef84b8f6d3e259ea8e5a2f7b3eb4/mail-f4d748dc2-universal-foss-delivery-unsigned.apk) |
| `8682580f` | Isolated `.nativeqa` app | 59,666,910 | `62088e7f1a3c05992c0a2c55364cebd0a5cde2e2280a88de9fae3b435e8eeeee` | [APK](../../../custody/android-rollup-nativeqa-dec05/f4d748dc219fef84b8f6d3e259ea8e5a2f7b3eb4/app-foss-debug.apk) |
| `8682580f` | Isolated `.nativeqa.test` instrumentation | 1,536,567 | `e25aa885558cc35e5e1a3e2928917d5a91018e17dee19b073b47c4fe7a7db95a` | [APK](../../../custody/android-rollup-nativeqa-dec05/f4d748dc219fef84b8f6d3e259ea8e5a2f7b3eb4/app-foss-debug-androidTest.apk) |
| `094e0864` | Unsigned delivery ARM64 | 9,725,818 | `6a72e8566ce05dee337e34c6580a94a8303d2961f8ee882fb40d383c178f5152` | [APK](../../../custody/android-rollup-release-dec05/094e0864df4dd4975bb9ad38c37d52d008582cff/mail-094e0864d-arm64-v8a-foss-delivery-unsigned.apk) |
| `094e0864` | Unsigned delivery universal | 18,502,256 | `930516af234b3d232edc8d720f1d79aa5bcbf8d6f84537e784641ca1644c1d98` | [APK](../../../custody/android-rollup-release-dec05/094e0864df4dd4975bb9ad38c37d52d008582cff/mail-094e0864d-universal-foss-delivery-unsigned.apk) |
| `e1523ecc` | Unsigned delivery ARM64 | 9,131,526 | `54342a65e522ce8a6631bf330ca323d0756935eef90afd9c299a1bd2eb015dcb` | [APK](../../../custody/android-cohort-release/e1523ecce668d5b1eaef84c43a3520d2d6dac81b/mail-e1523ecce-arm64-v8a-foss-delivery-unsigned.apk) |
| `e1523ecc` | Unsigned delivery universal | 16,324,528 | `62453f6f80d72d6dca9fb695b706389bfc0db737aeaa99f2047668dc3f88da59` | [APK](../../../custody/android-cohort-release/e1523ecce668d5b1eaef84c43a3520d2d6dac81b/mail-e1523ecce-universal-foss-delivery-unsigned.apk) |
| `75344064` | Isolated `.nativeqa` app | 57,335,162 | `7ec2357d74fadc869c034d2578e9b838af6a6192beb3b4d61901f66a457f02c5` | [APK](../../../custody/cohort-nativeqa-build/e1523ecce668d5b1eaef84c43a3520d2d6dac81b/app-foss-debug.apk) |
| `75344064` | Isolated `.nativeqa.test` instrumentation | 1,463,875 | `d314f94ecc17351788229b16281bbe72eef0e0b4ef6a28fbce98e07fef6dca2d` | [APK](../../../custody/cohort-nativeqa-build/e1523ecce668d5b1eaef84c43a3520d2d6dac81b/app-foss-debug-androidTest.apk) |
| `bde7d643` | Unsigned delivery ARM64 | 9,118,366 | `fb21d941dde5e7b4497810c39c9a8fa04fd17892c443e798c0004c93ff948f74` | [APK](../../../custody/android-storage-detail-release/bde7d64304bcaff545b5f6ec4b3e87c2423ec825/mail-bde7d6430-arm64-v8a-foss-delivery-unsigned.apk) |
| `bde7d643` | Unsigned delivery universal | 16,282,228 | `0cf8e72224f369f0e3c51613f7d1d29cb61517890684785d3c0f257654e5b53f` | [APK](../../../custody/android-storage-detail-release/bde7d64304bcaff545b5f6ec4b3e87c2423ec825/mail-bde7d6430-universal-foss-delivery-unsigned.apk) |
| `3c91bf54` | Unsigned delivery ARM64 | 9,116,318 | `4da7e36af4ac52d5b5e79fac49aef1d43149ec3a0d6601c21606d09abb258b65` | [APK](../../../custody/android-preview-validation-release/3c91bf54de15edc815280dd4571c6ce4af0e54bb/mail-3c91bf54d-arm64-v8a-foss-delivery-unsigned.apk) |
| `3c91bf54` | Unsigned delivery universal | 16,279,732 | `fdaccc09ffeb76e9a155ebfe9cbfac5d7c94a54d7a142acfa8348030488dfc33` | [APK](../../../custody/android-preview-validation-release/3c91bf54de15edc815280dd4571c6ce4af0e54bb/mail-3c91bf54d-universal-foss-delivery-unsigned.apk) |
| `3c91bf54` | Isolated `.nativeqa` app | 57,291,506 | `eed9f6b268b84a29e674f91b3d6e8e3af920435a8baec3e53fcc26e90fbbc4ca` | [APK](../../../custody/port-nativeqa-build/3c91bf54de15edc815280dd4571c6ce4af0e54bb/app-foss-debug.apk) |
| `3c91bf54` | Isolated `.nativeqa.test` instrumentation | 1,432,111 | `c653f3d9246285e64d3243b63396da70abee8249f9393c421e598c613cbb9870` | [APK](../../../custody/port-nativeqa-build/3c91bf54de15edc815280dd4571c6ce4af0e54bb/app-foss-debug-androidTest.apk) |

The separate debug-signed `3c91bf54` QA pair passed package isolation and build checks. Its compiled reader and server-form selectors await physical execution. [Selectors](../../tools/qa/README.md) · `port-nativeqa-build/3c91bf54de15edc815280dd4571c6ce4af0e54bb/verified.json`

CM received the `3c91bf54` unsigned ARM64 APK through native upload to Termux, and independent readback matched its byte count and SHA-256. Signing submission, a verified in-place update, physical QA admission and execution, and reader timing remain open. The latest verified personal CM installation is [15fd461f](#installed-checkpoint-15fd461f). `android-preview-validation-release/3c91bf54de15edc815280dd4571c6ce4af0e54bb/cm-arm64-stage.json`

<a id="portable-mail-cutover-7272c911"></a>

## Portable Mail cutover 7272c911, December 5, 2026

Seven additional production routes delegate decisions to Rust after `aa71747c6`. Android continues to own platform text measurement, input, network and persistence. `719ee9a53` separately updates delivery compression verification to use the generated Mail text catalog.

| Production route | Rust responsibility | Mail source | Paired or focused host evidence |
| --- | --- | --- | --- |
| MIME catalog | Extension and MIME-type lookup | `ed1fb5615` | 5,134 matched lookups |
| Outgoing MIME | Encoded words in headers and MIME parameter encoding | `ed1fb5615` | 2,200 wire comparisons per family, 19 JUnit cases and five attachment round trips |
| Storage mail parts | Accumulation of mail-part usage by category | `ed1fb5615` | 144 usage reports |
| Reader participant header | Visible names and overflow, inline date and LTR/RTL placement | `7272c911` | 100,000 seeded comparisons and 12 Robolectric checks |
| Incoming and outgoing server settings | Visible rows, choice projections and grouping, including validation presentation | `7272c911` | 1,072 projections, 16 ordinary Robolectric checks and one native-graphics check |
| Mailbox input and formatting | Parsing, formatting and validation used by setup, account identity and composer recipients | `7272c911` | 43,252 mailbox and 25,000 hostname comparisons, plus 65 JUnit checks |
| Special folders | IMAP role discovery, account assignment and setup/settings previews | `7272c911` | 52 matched synthetic folder cases, rerun against the combined host library |

The receipts bind the earlier MIME and storage checks to `ed1fb5615` and the combined host run to frozen Mail source `df9eb4d4` with SDK `0dc19b3a`. The final seal ties that producer and its registered inputs to `7272c911`. The combined run also passed 75 prior JUnit cases and four Rust groups of 12, 2, 2 and 10 tests. `ports-three-qa/report.json` · `ui-cutover-release/qualified.json` · `folder-roles-aa717/qualification.json`

Five synthetic server-form frames matched stock pixel for pixel. In API 28 Robolectric at 360 × 640 dp, English light theme and 1× font, both incoming and outgoing forms matched in ready and validation states. Both error fixtures focused the server field and exposed a localized accessibility error. A separate outgoing frame matched in dark Arabic RTL at 2× font. `server-form-projection-qa/ordinary-frame-parity.json` · `server-form-projection-qa/final-host-receipt.json`

The native qualification verified the `native-ui-components` pin `0dc19b3a47f53eab074c3db8df9bd9f23baf49ba` and the `native-ui` pin `a2b423e599b598a124643f8ac1bf3201b29666ab`. All four Android targets and the separate Linux x86_64 host build contain 28 registered components and 79 JNI exports. The source check verified 41 registered bridge files. The receipt records compiler, Rust archive and linked ELF digests per target. [Source pin](../../native/android-runtime/source.json) · [Engine pin](../../native/android-runtime/engine.json) · [Registered ELF digests](../../native/android-runtime/artifacts.json) · `ui-cutover-release/qualified.json`

| Android ABI | Aggregate JNI library bytes | SHA-256 |
| --- | ---: | --- |
| `arm64-v8a` | 641,640 | `da6acd39b94b74d942a650905bec742071d7adea0ea2b1388bc248a2c6e2dcc7` |
| `armeabi-v7a` | 457,636 | `caf36003fcde77606bd12240c9e7875cbadf181c8c6f8f436a973f7c79976ced` |
| `x86` | 736,944 | `6c5cc13980b342a187c512179c4c02cdf5b348012df5015457f07fadf7f233e9` |
| `x86_64` | 701,344 | `a3462e465361df11f9aa3c1b5310cc415101e0cae8c86ede5071ca6dc53b736f` |

<a id="7272c911-delivery-and-physical-qa"></a>

### Delivery and physical QA for 7272c911

The official cloud build produced both unsigned optimized `FossDelivery` APKs from `7272c911`, version 0.1.0 (4). Resources, R8, release lint, packaging and compression verification passed. The packages passed 16 KiB ZIP and ELF alignment, matched the registered native payloads and shared 631 identical non-native entries. The universal DEX retained declarations for all 79 registered JNI exports. The linked resource check covered nine generated plural defaults and 447 localized declarations. `android-combined-release/7272c91126190482049e960466ef9c610e99bca0/{verified,linked-plurals}.json`

| Unsigned delivery | Bytes | Change from `aa71747c6` | SHA-256 |
| --- | ---: | ---: | --- |
| ARM64 | 9,101,898 | +62,700 | `7d1411651e2e9cc7dffe79c385b5e429b0de94e9722227f7b794d42c84e5d38b` |
| Universal | 16,223,564 | +270,764 | `3ffc1ddf1b4fbe5bb9ffe612aa4a3f4c1bbd27caa497da9696e7ec463f07c407` |

The latest verified personal CM installation remains [15fd461f](#installed-checkpoint-15fd461f).

The fixture author reported a pre-package Kotlin compile and `javap` check for both selectors at `8f85005e`. The reader selector exercises synthetic recipients and date placement across widths. The server-form selector exercises row grouping and local validation with in-memory state. Physical execution of both selectors remains open. [Isolated Android fixture and selectors](../../tools/qa/README.md)

Physical reader and server-form interaction, TalkBack, focus, gestures, IME arbitration and reader tap-to-visible-glyph timing remain open. Live provider behavior, genuine provider consent and installed MCP pairing and revocation need separate evidence. Mail and preference schemas remain 92 and 32. Schema 1, cold recovery, and forward and reverse migration with preserved data remain open. Send verification remains restricted to test doubles.

<a id="portable-mail-port-aa71747c6"></a>

## Portable Mail port, December 5, 2026

Production source `aa71747c6` registers `native-ui-components` at `79a6f8a` and `native-ui` at `a2b423e`. `bc20fb166` removed the retired Kotlin UI AAR from the production graph and deleted `third_party/native-ui/dependency.gradle`. Production source has no imports of the retired `smallthingz.ui` namespace. `third_party/native-ui` retains the historical license and provenance, and the runtime inventory check rejects the legacy artifact and namespace. The port still has Android host code and application logic to migrate. [SDK pin](../../native/android-runtime/source.json) · [Engine pin](../../native/android-runtime/engine.json) · [Retired artifact removal](https://github.com/SmallThingz/BetterMail/commit/bc20fb166b872d743b8104bb721a99671e793647)

| Production route | Rust responsibility | Mail source |
| --- | --- | --- |
| SMTP reply parser | Enhanced status prefix parsing | `eea62b150` |
| IMAP folder name codec | Modified UTF-7 encoding and decoding | `53861108e` |
| MIME parameter decoder | RFC 2045/2231 parameter syntax, ordering and continuation assembly | `aa71747c6` |
| Plain-text extraction | RFC 3676 flowed-body reconstruction with `DelSp` | `aa71747c6` |
| Message-store threading | Extraction of message IDs from `References` and `In-Reply-To` | `aa71747c6` |

The first two ports have separate host evidence. The SMTP parser passed 43 tests. The folder codec matched 328,647 paired outcomes, including exceptions and UTF-8 pass-through, and the IMAP parser passed 52 tests. For the three ports integrated at `aa71747c6`, the combined MIME and flowed host suite passed 75 tests plus 100,000 synthetic UTF-16 comparisons. The MIME oracle matched 36,000 structured outcomes and the threading oracle matched 20,007 header pairs. The registered JNI matrix verified 101 bindings and four Android ABI libraries at `aa71747c6`. These checks cover the listed inputs and native boundaries. Live-provider behavior, physical interaction and end-to-end performance require their own evidence. `imap-folder-codec-qa/final-{smtp,codec,parser}.log` · `mime-flowed-qa/combined-{host-tests,mime-parity,thread-parity}.log` · `mime-flowed-qa/final-matrix.log` · [Runtime registry](../../native/android-runtime/components.json)

<a id="delivery-and-physical-qa-december-5"></a>

### Delivery and physical QA

Cloud built and verified both unsigned optimized `FossDelivery` APKs at `aa71747c6`. Resource generation, R8, release lint and packaging passed. Both APKs passed 16 KiB ZIP alignment and matched the registered native payloads. The ARM64 and universal packages had the same 631 non-native entries. Linked resources in both `c16986874` and `aa71747c6` had generated defaults for nine checked plurals with 447 localized declarations. `android-production-aa71747c6/{verified,linked-plurals}.json` · `android-production-on-disk/{apk,arm64-apk,linked-plurals}.json`

| Source | Unsigned delivery | Bytes | SHA-256 |
| --- | --- | ---: | --- |
| `aa71747c6` | ARM64 | 9,039,198 | `e3b6d2fc1da662b99880233fbcf2795491f20d12bb62a53ec024d4fac4d9d0ce` |
| `aa71747c6` | Universal | 15,952,800 | `7ac527353c13be97245e5629f2ba66bd378370bbe91676fb5787df995fb266f1` |
| `c16986874` | ARM64 | 8,997,406 | `b5586804e2b1845df89223f20854b5a9604590de1d213310ec2803bfcbea36e9` |
| `c16986874` | Universal | 15,785,784 | `0b4e56ea1340affb9f4ab332c2bc3bf330b47c9884a1da4daae12d083c13e599` |

The CM release operator rejected the `c16986874` universal input with `ABI or alignment` and the ARM64 input with `qualified identity` at line 7. The latest verified personal CM installation is [15fd461f](#installed-checkpoint-15fd461f).

The isolated `c16986874` physical suite ran zero tests. RD/DC stopped at an unverified touch-capable upper bar. The CM background preflight found an active instrumentation owner. Neither admission recorded a package installation, device input or capture. The current port still needs owned-window interaction, accessibility, gesture and IME checks, measured reader performance, and an independently verified signed in-place update. `nativeqa-c16986874-dc/admission.json` · `nativeqa-c16986874-cm/admission.json`

## Installed checkpoint 15fd461f

On December 4, 2026, CM installed signed ARM64 `15fd461f` over `f6cbfd7e`. Independent package readback confirmed the enrolled certificate, package UID and checked OS grants matched. CM retained the previous signed APK for rollback. The installed `app.smallthings.email.debug` is version `0.1.0` (4), 9,193,449 bytes, with SHA-256 `92e8c96140ed3f1329e19025117c0a38628b368ed4eb178b063044e763c65850`. Device verification covered installation and package state. Settings gestures, physical keyboard and TalkBack behavior, and live IMAP provider behavior remain unverified by this run. [Installed source](https://github.com/SmallThingz/BetterMail/commit/15fd461f73b61959fe9cfc38a223ccc1a225aea2)

Resource compilation, R8, release lint and packaging passed. The R8 mapping SHA-256 is `2cfc1b2aafd644a844233e777fc2f6d0e0321ef34a2e420bc11836f4a5703337`. The four Android libraries for the portable runtime match `f6cbfd7e` byte for byte, with feature mask `31`.

| Unsigned optimized APK | Bytes | Change from `f6cbfd7e` | SHA-256 |
| --- | ---: | ---: | --- |
| ARM64 | 9,186,049 | +2,064 | `8ad9e060c542bc864d844f3e2dcb6a15682b0c64842e5bb4e73a45b88929b255` |
| Universal | 15,517,851 | +2,196 | `aa600c881af667d3b12ca8ca5a0c942ebf3a74179062a3e1e326a63bccddcba1` |

- **General Settings Search.** All three API 35 host cases passed after the predictive Back correction. LTR and RTL previews retained the query, cancellation restored Search, and commit returned to the original subsection. The reduced-motion preview stayed stationary, and immediate reopen worked in the LTR case. The predictive Back tests used AndroidX gesture dispatch in Robolectric. All three API 28 toolbar regressions also passed. Physical swipe and IME arbitration remain open.
- **Message list date/time.** One API 28 host test used the release's unminified delivery classes and the shipping Kotlin chooser. Across four Activity instances in one process, Escape and pause preserved the setting, an outside tap saved the browsed choice, and reopening restored the saved selection. Physical interaction and fresh-process persistence remain unverified.
- **IMAP COPYUID.** The Kotlin correction kept successful transfers with missing destination mappings distinct from malformed or partial receipts and prevented retrying an acknowledged transfer to resolve a pending flag change. Its source-matched host tests passed 68 protocol and journal controls and ten API 28 SQLite controller and recovery cases. [COPYUID source](https://github.com/SmallThingz/BetterMail/commit/63b1696d178e989abb51dc6f7a3164a362c0aa67)

<a id="installed-checkpoint-f6cbfd7e"></a>

## Earlier checkpoint f6cbfd7e

CM installed the signed ARM64 build of `f6cbfd7e` over `2434f93b`. The in-place update retained the enrolled certificate, package UID, checked OS grants and previous signed APK for rollback. The signed `app.smallthings.email.debug` was version `0.1.0` (4), 9,189,353 bytes, with SHA-256 `f82ffc5ea790a79369f59c4ce29d5ec346f8b469c53df3c9e86818c2b646be95`. The intervening source-only commit `fa07df321` removed the duplicate debug logo. Debug and delivery inherited byte-identical vector XML from `main`. [Installed source](https://github.com/SmallThingz/BetterMail/commit/f6cbfd7e89e2f986e659edb3732b9d0e309ab46e) · [Logo cleanup](https://github.com/SmallThingz/BetterMail/commit/fa07df321596044b299def730b7969a1ed701bb5)

The optimized build passed resource compilation, R8, release lint and packaging. R8 mapping SHA-256 is `03d69240c3a0ada2d6edafe366729d072529706bef59d58b9f6d266b78a5bb4f`. The optimized DEX retains the calls from the primary RecyclerView row bind to `projectNative` and from header measurement to `stacksNative`. All four Android libraries expose both methods. Feature mask `31` covers Home, Storage, Inbox rows, composer and notifications. Portable reader presentation bit `32` is disabled. The standalone producer is pinned at `f828cd61f71b140cda6d48815472a71d51cf62d8`. [Producer pin](../../native/android-runtime/source.json) · [Registered outputs](../../native/android-runtime/artifacts.json)

| Unsigned optimized APK | Bytes | Change from `2434f93b` | SHA-256 |
| --- | ---: | ---: | --- |
| ARM64 | 9,183,985 | +2,980 | `45de6d7034c0a3b87ccebd0a5b6357a72ff2fef5801e2aee01892a4d54edbaa3` |
| Universal | 15,515,655 | +5,564 | `2e5ead8b1339b73ba3af4040d6f67eb523531c095794076efc510427f07c0286` |

The APK changes also include the participant-menu fix. The preceding composer and notification checkpoint `2434f93b` measured 9,181,005 bytes on ARM64 and 15,510,091 bytes on universal, up 4,296 and 9,404 bytes against its paired `02100290` baseline.

All 13 host Inbox controls passed, covering row reuse, layout, accessibility, input ownership and graphics. Across five measured synthetic RecyclerView traversals per implementation in Robolectric, median calling-thread allocation fell from 691,328 bytes on the stock row to 621,880 bytes with the shipping native row, a 10.05% reduction. The prior qualified native row used 645,072 bytes. Physical Inbox interaction, scrolling and frame timing remain unverified.

## Renderer source verification

Commit `bc8266461fb2` exposed the Mail renderer under `native/mail-renderer`. The normal Gradle generator produced the shipping AAR (SHA-256 `a68f79fe81cb6beb3e7170e7d3d5a9ad111c1d61052d5712f5603416b4233811`). The next invocation reused its configuration and reported the generator up to date. The assembled FossDebug APK contained the same renderer bytes as the then-installed `e3fdea6c` release for all four ABIs. All 68 freshly compiled Java classes matched. The decoder accepted 12 matching native outputs and rejected each truncated counterpart.

<a id="installed-checkpoint-e3fdea6c"></a>

## Earlier checkpoint e3fdea6c

CM installed signed ARM64 `e3fdea6c` over `62fcf3ee`. Its signed APK SHA-256 was `6b5e5d2bacfb2851e4d540c3d1b76840ba65af671e6a811c8f0179fc3b1307a3`. The enrolled certificate, UID 10842, checked data metadata and 14 OS grant rows matched. Personal Mail remained closed and CM retained the signed 62fc APK for rollback. The receipt is `accepted-build-delivery/integrated-e3fdea6c7df0/cm-operator-closure.json`.

This checkpoint used the portable runtime for Home account and folder selections and for Storage chart and legend presentation, category actions and byte reconciliation. IMAP delegated command planning to the Mail Rust crate before writing to the connection. Host checks exercised synthetic streams, mounted Home and Storage screens, a change of classification during a press, and an authenticated MCP session. An unavailable attachment provider initially produced zero. The correction restored unknown size and passed all ten tests in the affected class.

Gradle generated three shared UI bridge sources and the legal notice from pinned portable source `12a652da`. Each of the four ABIs has one aggregate library. The optimized ARM64 and universal APKs measured 9,176,633 and 15,500,607 bytes, up 402,871 and 1,502,308 bytes over 62fc. All eleven JNI definitions retained executable DEX callers. Both artifacts resolved the 265 setup and 212 Storage summary strings checked across 53 locales. Source and package receipts are under `retail-composition-62fc/` and `adversarial-dec03/retail-native-62fc/`. Device UI, newsletter latency and physical IME checks have separate evidence.

## Earlier checkpoint 62fcf3ee

CM installed the signed ARM64 build of `62fcf3ee` over `bb3e7c21`. The installed SHA-256 is `2e718384141adbd28a60ff3cfba6e387739455f8585cb7326b3b156c23fd7b4b`. The enrolled certificate, UID 10842, checked data metadata and OS grants matched. Personal Mail remained closed, and CM retained the signed bb3e APK for rollback. The receipt is `accepted-build-delivery/integrated-62fcf3eee5b8/cm-operator-closure.json`.

Setup and the server form share Latvian and Norwegian Bokmål strings for the password field and both visibility actions. Stock returned English in Android configuration tests for lv, nb and nb-NO. The six focused app checks passed on this exact release tree, including all three configurations, the mounted Arabic setup screen and two reader compatibility checks. Both optimized resource tables retain the 53 supported locales and resolve all 265 expected setup labels. In each APK nb-NO inherits the generic Bokmål strings.

The renderer shares parsed legacy-table declarations within a single document, retaining up to 1 KiB of key text. All four stock Android libraries reproduced byte for byte before the paired builds. The native suite passed 19 cases, and 102 wire comparisons and 54 recovery requests matched. Earlier resident Linux trials reduced small-class allocation from 394,144 to 379,712 bytes per Exa render and from 178,336 to 173,728 for Vercel. Resident Vercel CPU medians fell in both runs. The second fresh-process Vercel series instead rose from 1,410.4 to 1,538.5 µs. Physical Android first-glyph and end-to-end latency remain open.

With the other bb3e inputs fixed, the renderer added 544 packed bytes on ARM64 and 3,192 on universal. This release also changes localized resources. Its optimized ARM64 and universal sizes are 8,773,762 and 13,998,299 bytes. The release evidence is under `adversarial-dec03/retail-setup-back-d51c/`.

The private predictive Back candidate for Settings reproduced an AppCompat child-ownership exception on restored filter collapse and failed an intermediate General Settings search transition. The later General Settings correction has separate evidence at `15fd461f`. The portable native chart and Reverb experiments also remained separate from this release.

## Earlier checkpoint bb3e7c21

CM installed the signed ARM64 build of `bb3e7c21` over `ead1bc67`. The installed SHA-256 is `9d061d9f40f4e401624e8651445fbdff880d7c6b8279603f75bc4686b4bbd3a1`. The in-place update retained UID 10842, the enrolled certificate, checked app-data metadata and OS grants. Personal Mail remained closed, and CM retained the prior signed APK for rollback. The receipt is `accepted-build-delivery/integrated-bb3e7c216826/cm-operator-closure.json`.

A user who tabs to Undo can focus it or hold Enter across the original deadline without losing the action. Leaving the action or cancelling the press resumes the remaining timeout. The ordinary two-button Android focus control passed. Five registered host cases reproduced the premature dismissal or deletion on stock. The corrected notice passed all 25 tests, including single activation, cancelled key release, ordinary expiry, replacement, detachment and deletion-owner callbacks. These checks used a visible API 28 host window. Physical keyboard behavior remains unverified.

The normal Debian delivery entry ran resource compilation, R8, release lint and packaging in four separate JVMs. The R8 mapping stayed unchanged through lint, and packaging reused the R8 output. Both optimized APKs passed the dependency, notice, manifest, resource and native alignment checks.

## Earlier checkpoint ead1bc67

CM installed the signed ARM64 build of `ead1bc67` over `b5ba4436`. The installed SHA-256 is `0c00ef6a579f58832f6cef7d6e0ca82e4f39e0cc49a877d32b45d9a2e5686133`. The enrolled certificate, UID 10842, checked app-data metadata and OS grants matched before and after the in-place update. Personal Mail remained closed and CM retained the prior signed APK for rollback. The receipt is `accepted-build-delivery/integrated-ead1bc67691d/cm-operator-closure.json`.

This checkpoint counted distinct remote IDs in a set and classified accepted messages in their original order for IMAP and POP. POP retained exact string comparison for opaque IDs. The same 27 registered protocol tests passed on stock and candidate. An additional 48 synthetic full-protocol cases per build covered duplicates, opaque and colliding IDs, date cutoffs, and enabled and disabled remote deletions. No live provider was used.

For 5,000 distinct remote IDs plus one duplicate on OpenJDK 21, median managed allocation fell from 513,336 to 398,104 bytes per IMAP poll and from 396,872 to 321,656 bytes per POP poll. The medians summarize 27 sample means per workload across three fresh processes. Median calling-thread CPU fell from 372.5 to 343.5 µs for IMAP and from 223.0 to 203.9 µs for POP. The opaque POP subset used 8.3% fewer bytes and 1.9% more calling-thread CPU. Android heap residency and provider latency remain unmeasured.

The optimized ARM64 and universal builds passed release lint, R8, dependency, manifest, resource and native alignment checks. The private Android account-chooser tester separately passed compiled window and package ownership checks. Physical execution remains pending.

## Earlier checkpoint b5ba4436

CM installed the signed ARM64 build of `b5ba4436` over `e56bdc78`. The update retained the enrolled certificate, UID 10842, OS grants and checked app-data metadata. Personal Mail remained closed and CM retained the previous signed APK for rollback. The installed SHA-256 is `bbfb2521b4000208f005d602c1a851661cd17b4103687941274e78ec4f28090f`. The receipt is `accepted-build-delivery/integrated-b5ba443651dc/cm-operator-closure.json`.

Both optimized APKs resolved all 265 expected onboarding strings across 53 locale configurations. The mounted Arabic setup screen exposed the translated email and password hints, both password visibility actions and Retry through Android accessibility. Six generic Latvian and Norwegian Bokmål password labels used the English fallback in this build.

The Storage category heading fits on two lines at 320 dp and double text size in English and Arabic. The standard-size title remains on one line. The Arabic category and retry screens keep the original filenames, and local-copy removal has its own confirmation. Twelve folder action tests passed, including mixed-account selection, colliding folder IDs and a stale result after a replacement picker opened.

The reader reused a gradient contrast calculation for repeated matching text and backgrounds. In the 256-element host fixture, allocated bytes fell from 513,416 to 25,856 and thread CPU from 1.156 ms to 0.130 ms. The physical V3 paint comparison separately verified the earlier invalid-direction and partial-coverage repairs in Light and Dark. Its package predated the neutral-surface change. The paired timing APKs were sealed. Device admission stopped before installation, so selected-message tap-to-visible-glyph latency remains unmeasured.

Release R8, lint, dependency notices, native alignment and both optimized package checks passed. This build used the Kotlin account picker and Storage views. The portable UI library separately published Common Select at revision `67d73b8e` after host ABI and Android cross-link checks. The private minified native menu added 367,678 bytes to its matched ARM64 control. The native preference experiment reduced managed allocation but increased host save time for each of the three workloads.

## Earlier checkpoint e56bdc78

CM installed the signed ARM64 update over `1ad67158` with the enrolled certificate. The installed SHA-256 is `2e9bfff1af139ae36f7d3f8fd55a971119d1e286373524fcdfa8b47913d97c32`. The in-place update preserved UID 10842, checked app-data metadata and OS grants. Personal Mail remained closed. The receipt is `accepted-build-delivery/integrated-e56bdc786702/cm-operator-closure.json`.

The geometry repair backs text where a partial or offset gradient leaves it exposed. The neutral-background correction uses the selected theme surface in the exposed area. All 25 geometry and projection cases passed on the host, with a separate paired check reproducing the missing backing. A second paired projection check reproduced and verified the neutral-surface correction. The isolated V3 Android paint package predates the neutral correction.

All six focused Storage and preview controls passed. The Arabic inspection dialog labels its Select action and distinguishes removable and protected items. The policy dropdown shows localized warnings and amounts. The grouped message preview exposes the visible count once to accessibility. On the double-text-size warning screen, some category and empty-state labels still appear in English, and the toolbar title truncates.

The ordinary three-phase Debian delivery entry compiled resources and Kotlin/Java, ran release R8 and lint, and packaged optimized ARM64 and universal APKs. The release retained the enrolled package identity, native payloads and checked resource configurations.

This build used the Kotlin account picker and Storage screens. Comparative host tests rejected the proposed native preference batch on cost. The native menu and inspection experiments remain private. Selected-message tap-to-visible-glyph latency and a separate repeated-gradient planning optimization still require their own qualification.

## Earlier checkpoint 1ad67158

CM installed the signed ARM64 build of `1ad67158` over `292bd3d1` using the enrolled certificate. Package UID 10842, version 0.1.0 (4), checked OS grants and app-data metadata matched before and after the update. Personal Mail remained closed, and CM retained the previous signed APK for rollback. The installed SHA-256 is `7036a0d0e68725a9ca639d159a1233d2b835400e7c8ea305efc2a8531ea35698`. The receipt is `accepted-build-delivery/integrated-1ad67158fa85/cm-operator-closure.json`.

Three source-bound host runs covered this release. All 31 Compose sender, Settings Back title, IMAP and POP3 sync checks passed. All nine early-image recovery and ownership checks passed. Four selected-reader checks passed for reusing a completed neighboring projection only when the current selection, content and policy matched. These runs did not measure physical tap-to-body latency. Keyboard Undo still has two unresolved focus controls and its proposed change is outside this release.

The normal optimized build fully compressed the universal APK once, then aligned the ARM64 split with the Android SDK. All 629 compressed ARM64 entry streams matched the corresponding universal streams. Release lint, runtime dependency inventory, manifest comparison, resource configurations, native alignment and signing passed. The native Storage inspection consumer and merged reader gradient were separate experiments. This build used the Kotlin account picker. The portable menu library had independent host controls.

## Earlier checkpoint 292bd3d1

CM installed the signed ARM64 build of `292bd3d1` over `f1ae34cb` using the enrolled certificate. Package UID 10842 and the checked package metadata and OS grants were preserved. Its signed APK SHA-256 was `6b97a13a5e1f4147f58b4dd18e16eb08b401ce153ffbc86c7d5d61d8cfce0bc7`. The in-place installation receipt is `accepted-build-delivery/integrated-292bd3d16355/cm-operator-closure.json`. Private message rows were not opened during this update.

The portable menu library at `2ce3a06` passed 24 host tests. This Mail build used the Kotlin picker.

## Earlier checkpoint f1ae34cb

CM installed the signed ARM64 build of `f1ae34cb` over `3d783711` using the enrolled certificate. The package retained UID 10842, its existing app-data ownership and checked OS grants. Personal Mail remained closed. The operator did not open private databases or count their rows during this update. The signed APK SHA-256 was `f168569bd2919ca5efab13bb9a1d42d4de6ea6e0127a203d372281363909272f`. The installation record is `accepted-build-delivery/integrated-f1ae34cb3082/cm-operator-closure.json`.

## Earlier checkpoint 3d783711

CM installed the signed ARM64 release from 3d783711 over 806e5425. The package retained UID 10842, the enrolled signing certificate and the checked package metadata and OS grants. The signed APK SHA-256 was f3246b051eb242b18d5bbfa4fa3b9c51b3c3b4c83b5840cee67deb8ab773d584. The fresh synthetic ART run 6e08269d94c1404fa7466457a392a179 (native-chain receipt 47f44c91) completed all five phases against the optimized candidate. The earlier c133 attempt has incomplete terminal evidence.

## Earlier checkpoint 806e5425

CM installed Mail `806e5425e25fb55d7fc395622c9d6fa46d471502` by in-place replacement. The signed ARM64 APK for `app.smallthings.email.debug`, version 0.1.0 (4), was 8,763,138 bytes, with SHA-256 `2ac20c6c7db44e37df16f06a914945f43f291969c5ec68dbf1beab495569fea0`. Signing verified the enrolled certificate, 628 payload entries and 16 KiB native alignment. Optimized ARM64 and universal packaging passed. This checkpoint used mail-store schema 92 and SmallThingz UI `cbafb22be7ea37ac2d81f6ab1d181abdd85a8b51`, with AAR SHA-256 `ae16bf219db5132ecc89b748f8f35ce6ddbb2e3521fb2f6901f2cd0e44bb235c`.

UID `10842`, first-install time, credential- and device-encrypted app-root owners and inodes, database and preferences file-family metadata, MCP policy, package grants and notification mode matched before and after replacement. The observer counted three mail-store files, one MCP connection and zero active MCP operations both times. All three stores and the preferences database had nonempty write-ahead logs or journals. Twelve aggregates therefore remain unknown. These cover accounts and unfinished accounts, folders, messages, parts, read/starred/answered flags, outbox, drafts, pending commands and active compose actions. Personal Mail remained closed and the operator closed all its jobs. Private receipts are `accepted-build-delivery/integrated-806e5425e25f/{build-handoff.json,cm-sign-receipt.json,cm-in-place-update.json,cm-operator-closure.json}`.

The published code shows folder loading status once and preserves queued mailbox scopes across optimized releases. Separate host suites passed eight folder-status, eight serializer and eleven controller cases. A synthetic Android Runtime fixture completed five on-device phases using optimized code. Two historical producers supplied four serialized commands. The candidate read those and two descriptive v1 controls, then a fresh process reopened all six canonical records byte-for-byte. It rejected v0, unknown or mixed fields, future versions and changed hosts. Cleanup removed the fixture. Private evidence is in `release-semantics-3e4/cm-art-806e5425e25f/f28329e0d6f6471bb0ea5f3e48a15f17/qualification.json`.

<a id="installed-checkpoint-3e4d8481"></a>

The earlier `3e4d8481` installation matched all 15 aggregates in its own before-and-after audit (`accepted-build-delivery/integrated-3e4d84810e51/cm-in-place-update.json`). Earlier settings work passed 52 distinct host cases, and the retail editor correction reproduced two stock failures and passed 14 candidate controls. Physical settings Back, IME, TalkBack and whole-app acceptance remain open. The combined folder list and storage/MCP changes remain private. The separate portable native UI source retains catalogs for 53 packaged locales, with minified Mail consumer and physical route verification still open.

The private compact reader pipeline passed corrected unit-source compilation. Its eleven-class test invocation then failed at the resumed-reader spinner check (`ReaderDelayedLoadingTest.kt:5955`) and subsequently reported `ENOSPC` and Java heap exhaustion, with no fresh JUnit XML. It has no runtime or performance qualification. Private custody tracks these separately in `adversarial-dec03/sole-builder-queue.md`.

The isolated CM floating-window reader check stopped before input because it could not establish trusted presentation. RD yielded to Vesper's active lease before installing or dispatching selectors. The reader error and Undo actions remain unrun in these attempts. The original error selector covers dialog visibility and Back dismissal only. Actual Retry interaction, completed Undo and touch-to-visible-glyph timing still need physical evidence. Private receipts are `r31-floating-functional/v3/operator/error-closure.json` and `r31-physical-1f1ae0a0/rd-functional-admission-52518.json`.

Earlier sections below retain the outcomes and installation identities recorded at each checkpoint.

## Earlier verification

The [C197 and earlier verification record](https://github.com/SmallThingz/BetterMail/blob/0cf0cad96185d4fbcca69c95704fdb913968809d/docs/verification/latest-increment.md#c197-reader-source-and-verification) retains the original measurements, failed replays and device limits. The [historical status index](https://github.com/SmallThingz/BetterMail/blob/0cf0cad96185d4fbcca69c95704fdb913968809d/docs/verification/current-fork-status.md) links each checkpoint to its source, fixtures and outputs.
