# Current fork status

Personal CM has `806e5425` installed as of 2026-12-04. The sections below are historical snapshots. The current signed artifact, preservation evidence and open verification are recorded in the [installed checkpoint](latest-increment.md#installed-checkpoint-806e5425).

## C197 source, build and installed revisions

| Revision | Verified result |
| --- | --- |
| Email `f5e32d1b` with Native UI `4e9356c0` | Both Home layouts isolate pressed staging and pooled WebView resets from ordinary content traversal. The reset host has source review, Kotlin syntax and AAPT2 resource checks. Runtime regressions and the full replay remain pending. |
| HTML cleaner `9342e94f` | All 38 standalone JVM cases passed. Rendered reader paper still requires verification. |
| Optimized production `a2747beb` | The unsigned 8,100,222-byte APK passed static checks with Native UI `4e9356c0`, and both original output directories were restored. The seal has `installEligible=false`. |
| Isolated benchmark `d839cd1e` with Native UI `eb6f30a5` | The one-test startup guard passed. The plain-text replay failed after Back with a `NullPointerException` in `FrameLayout.layoutChildren`. The first verified body took 1,060.628 ms and 9 of 82 frames missed their deadlines. A complete plain-text aggregate and the HTML run remain pending. |
| Personal installation | C182 is the last verified personal installation. |

The current verification covers the listed source, component and artifact checks. Build admission, host runtime and physical qualification remain open, so production readiness remains unverified. [Build and UI pin](c196-reader/README.md#latest-published-native-ui-source) · [Failed replay](c196-reader/README.md#successful-runner-startup-and-failed-reader-replay) · [Current source and holds](c196-reader/README.md#staging-reset-and-css-verification) · [C182 installation](c182-reader/delivery.md)

## C193 reader preparation candidate

The candidate removes a blocking account lookup from selected-reader image-consent validation, reoffers a fresh bounded neighbor read after an untyped list refresh, and publishes the image policy when a gesture claims an idle renderer. Eligible already-committed plain-text renderers can obtain their final parent layout while the loading pane remains selected; decoded content, account identity, geometry and a fresh visual fence still gate exposure. Animation durations are unchanged. Native UI is updated to observed upstream `be8d5500be7fb908c3ce8ad9514d981829198b45`.

On the preceding UI pin, the account-policy baseline reproduced two expected failures and its candidate passed six cases. The neighbor-refresh baseline reproduced one failure with four controls passing; its candidate passed seven cases. The combined early-layout/image-policy baseline reproduced three expected failures; its candidate passed 31 cases. These are separate source-bound runs, not a single combined test count or physical speed result. The new UI pin and Android popup capture correction still require compilation and rendered qualification.

C192 isolated QA is installed; personal CM remains C182. Three C192 ordinary opens measured 728.7/384.5/383.3 ms from touch-up to submitted body at the unchanged 0.5× setting. The RTL overflow capture failed its image-size check; dark paper and light footer runs remain unqualified. Original failures, uncertain caller boundaries and native transfer receipts are retained. C193 device timing, remaining UI flows and preserving personal installation remain pending. No private-provider operations or real sends were performed. [Evidence and remaining work](c193-reader/README.md)

## C189 reader preparation and viewport recovery

The candidate starts background-only WebView provider work before window setup, accepts a ready local preview on gesture intent, and reuses a neutralized spare for a different held inbox row. It adds nonblocking optional account-cache checks, bounds pending documents to the actual body viewport above the footer, and rejects stale layout fences. Temporary detach/reattach keeps only the current traversal callback. Empty, attribute-free head styles in simple prose retain the existing 16 CSS pixel prose gutter; authored spacing remains intact. Animation durations are unchanged. Native UI remains pinned to published `124990956e72cb5bcd6ef81a5d406b9d03f830f8`.

Host evidence is bounded and source-bound. The pregesture candidate passed 26 selected cases after the observed missing-preview and resize-fence baseline failures. The follow-on baseline reproduced eight intended failures with 12 controls passing. Its candidate passed 21 of 22 cases; a supplemental reattach test did not drive the required layout and remained failed. A test-only layout correction passed four focused cases on unchanged production inputs. The composite qualification covers those four fresh results plus 18 retained passes, not a single green 22-case run. Original compile, admission, fixture and regression failures remain preserved.

Exact follow-on evidence: baseline `c189-followon-host-v5-baseline.b3ubi3pv` (summary SHA-256 `c888ab8475d023a78f1a96f8c22480583cb423d1a455c6f91fcaa5f20f18fe84`); original unqualified candidate `c189-followon-host-v5-candidate.k0a6doag` (`6160ac252c58b9768430d834e473cc7e135f0f26b4ebabc51f6efc8e4076106b`); focused recovery `c189-detach-host-focused.ehkzua8n` (`3ac840a6c2bc1391213286fa56cace291cccc63c5993ccb81008dfa929adeb07`). Production fingerprint is `5bc75c6aafbad606aff9b60942c69a6361e95dfd065cdb2aa54056a114cc81e5`. Original journals, XML hashes and composite binding are retained in the cloud verification ledger.

Reviewed Android fixtures correct owned-popup viewport checks and include a source correction for the earlier optimized Kotlin linkage failure. They add empty-style light/dark gutter capture cases and instrumentation to measure rapid Back-to-different-message preparation separately from ordinary opens and ART profiling. Independent source councils cleared the bounded production integration and visual calculations. C189 APK packaging, linkage validation, rendered light/dark/large-text/RTL checks and physical timing remain pending. No speedup or whole-app readiness is claimed. Personal CM remains C182 and isolated QA C188; no private-provider operations or real sends were performed.

## C188 reader verification

C188 adds nonblocking pending-reader account checks, the reviewed Native UI focus update, and corrected paper and bounded overflow fixtures. The focused account and dropdown host run passed all 12 cases. Its 8,083,838-byte optimized unsigned APK and isolated QA pair built. Native whole-file transfers, preserving QA replacement and readback passed. Three ordinary opens measured approximately 549/360/284 ms from touch-up to submitted body at observed 0.5× animation settings; these do not establish a speedup. The RTL overflow viewport assertion failed, and the light-paper fixture failed with an optimized Kotlin method-linkage error before capturing a frame. Both original failures remain retained. The isolated ART trace identifies main-thread inflation and traversal work but does not measure production speed. CM retains C188 isolated QA and C182 personal Email. [Source and verification scope](c188-reader/README.md)

## C184 Android reader recovery

The C183 device test exposed an Android ICU regex initialization failure that host Java tests missed. C183 passed cloud packaging and reached isolated QA, but is held from personal installation. The literal closing brace is now escaped; native ICU rejects the original and passes the correction. Rebuilt Android and rendered validation remain pending. Personal CM remains C182. [Failure and correction evidence](c184-android-reader/README.md)

## C182 fullscreen recipient handoff

C182 is installed on personal CM and isolated QA. Native file transfers, signing, preserving installation and independent readback passed. The 8.07 MB signed APK preserves app data identities and permissions. Multipart, ordinary-text light/LTR and large-text dark/RTL checks passed. Subsequent timing and light/large-text/RTL runs failed caller preservation and remain unqualified. [Host evidence](c182-reader/README.md) · [Delivery and remaining work](c182-reader/delivery.md)

## C181 multipart swipe

Isolated QA C181 passed the multipart cancelled drag and retry, including exact HTML, geometry, unread state and image-consent checks. C180’s light/LTR and dark/RTL cases passed at 2× text. Static captures support the recorded appearance. Continuous motion, normal 1× rendering, live-provider behavior and device performance remain unqualified. Personal CM remains C177. [C181 delivery and physical evidence](c181-reader/README.md)

## C180 passive rendering correction

The passive reader now returns its own prepared HTML for Chromium’s exact empty metadata request, fixing the code path that produced the captured WebView error page. The reproduced host failure now passes, with all 68 focused checks passing. UI is pinned to published `5fd1733a`. Physical content, swipe geometry and performance still require qualification; personal CM remains C177 and isolated QA C178. [Evidence and remaining work](c180-reader/README.md)

## C179 crypto recovery and C178 rendered diagnosis

The crypto recovery candidate passes 90 focused host tests after five observed baseline failures. The actual C178 held-swipe capture exposes a blocked inline HTML document and a WebView error page; the expected message body is absent. That rendering defect remains open. Personal CM is C177, with data/signing/grants preserved; isolated QA is C178. [Crypto evidence](c179-crypto/README.md) · [Rendered failure](c178-reader/README.md)

## C177 held swipe and first-frame scheduling

The reader candidate keeps a held source alive across row replacement, preserves the selected image menu, and waits for a qualified frame before attachment and neighbor work. Its latest UI pin is `f1825208`. Focused reader, MIME and frame checks pass, with original failures and host-fixture limitations retained. Both packages built. The signed production APK was installed on CM with its existing certificate, data-directory identities and permissions preserved. Personal Email was installed as C177, with independent installed readback; isolated QA subsequently advanced to C178. Multipart swipe and plain touch-open remain UNQUALIFIED due to a renderer URL mismatch and a changed caller boundary, respectively. The dark content capture remains UNKNOWN because caller focus was unavailable at cleanup. [Evidence and remaining work](c177-reader/README.md)

## C176 shared UI and reader construction

The candidate updates shared UI to published revision `f908a4982b0b9af44c9f3a46569fe68cde837bd0`, including the latest observed upstream changes. XML-owned reader labels avoid a redundant initial color transition and share palette resolution only within the same themed inflation. All 106 focused host tests and shared Android fixture compilation passed, with original failures retained. The export backdrop now has an ordered-pixel check for shared grain through light/dark/light changes. The 8,049,874-byte production APK and isolated QA pair built and passed static checks. Native file tools transferred the QA pair to CM, where preserving replacements and readback passed. The multipart swipe and touch-open runs remain UNQUALIFIED; the first timed out during the held-drag predicate, and the second changed the caller boundary. A separately bound dark-header image confirms the naked subject, right-side star, body gutter and shared texture. Personal installation remains C166. [Host evidence](c176-reader/README.md) · [Artifact and physical evidence](c176-reader/delivery.md)

## C175 reader and settings corrections

The candidate preserves idle swipe preparation across layout, admits unthreaded stored messages, adds verified text gutters beside simple images, and avoids constructing the numeric progress label during fast opens. It also fixes starred-count consumers, settings ownership and incomplete-draft recovery. Focused host passes and the original failures are recorded separately; the Android fixture source compiled. Both themes passed the bounded rendered gutter comparisons. C175 has not yet been packaged or physically qualified. [Evidence and remaining work](c175-reader/README.md)

## C174 reader readiness, image actions and backgrounds

Inbox touch-down can prepare bounded plain-text mail through the selected reader’s converter and cache. A held swipe retries a late-mounted neighbor when its view becomes ready. Selected content is uncovered at its matching visual fence, while attachment work stays deferred. Image consent fits beside the account or moves to overflow; resize, RTL prefix and badge-paint corrections keep that label readable. Eligible simple prose uses the native textured backdrop. Native UI is pinned to `b43570350677333e57361ee8a26aa0cfb467686f`.

The combined host run passed 164 tests. A subsequent five-test badge-paint run passed, and the corrected rendered header shows the account text on its textured surface. Original failures and bounded qualifications remain recorded. C174 was built, natively transferred and signed. Its isolated QA pair is installed, but actual reader timing remains slow and the multipart case failed before swipe. Newsletter captures remain UNKNOWN at the focus boundary. The verified personal CM installation remains C166. [Delivery and physical evidence](c174-reader/delivery.md) [Evidence and remaining work](c174-reader/README.md)

## C173 offline multipart swipe display

Eligible, fully stored multipart mail can now supply sanitized HTML to an already-ready swipe renderer. Passive cache reads preserve the order of selected entries, and the selected reader continues to own opening the message and enabling remote images. The C172 baseline reproduced the missing multipart preview. The scoped C173 host run passed all 63 tests in 150.9 seconds. The recorded inputs matched before and after.

Producer `9f9813e` built the optimized APK and isolated QA pair. CM received all three through native uploads and signed the optimized APK. The personal installation remains C166. CM replaced and independently verified both isolated QA packages, preserving their data containers and grants. The multipart fixture failed before capture or swipe with `NoSuchFieldError` for `message_view_show_remote_images_action`. Physical swipe rendering and latency remain unqualified. [Artifact hashes and physical receipt](c173-reader/README.md)

## C172 multipart reader preparation and swipe fallback

Eligible, fully local plain-text and HTML alternatives can now prepare sanitized HTML before selection. A swipe whose passive renderer declines the current target can continue with bounded local preparation. The multipart candidate passed 26 host tests. The combined pager and reader host run passed another 57 tests, with zero failures, errors or skips. Earlier failures and review findings remain recorded.

Producer `12411f9` built an 8,048,882-byte optimized unsigned APK. Exact static checks passed, and independent DC readback matched the native whole-file transfer. The isolated QA pair remains C171. C172 signing, installation and physical verification remain pending. [Evidence and limitations](c172-reader/README.md)

## C171 stable pending image-consent row

The baseline reproduced a 52-pixel reader-body jump when the remote-image action appeared. Eligible pending messages now retain an inert row through selected-header loading. A changed message part or image policy retires the row. The candidate passed 149 host tests and Android fixture compilation. Ten retained header frames match C170.

Published producer `6b9fc2b` built an 8,048,882-byte optimized unsigned APK and a matching isolated QA pair. QA staging recovered from a disk-space failure using the original compiled APKs. All three passed cloud static checks and reached DC with matching SHA-256 hashes. C171 physical geometry, latency, production signing and installation remain unverified. C166 is the last verified personal CM installation. [Evidence and limitations](c171-reader/README.md)

## C170 reader preparation and shared chrome

The candidate pins Native UI `dafb466e` with 1,265 verified inputs. It removes the reader subject card, adapts attachment and recipient layout, applies shared grain and bounded neutral HTML theming, and starts local preparation on row touch and swipe intent. A ready renderer can be adopted by the selected message, with its authoritative document kept behind a matching visual fence.

The final eight focused host tests and Android fixture compilation passed. The reviewed light, dark and large-text frames include the corrected attachment icon and keyboard focus outline. Earlier failures remain recorded. Remote-image consent and attachment metadata can still add rows after selection.

Published producer `39c7a9e` built an 8,048,882-byte optimized unsigned APK and a matching isolated QA pair. All three passed cloud static checks and reached the RD exchange host with matching SHA-256 hashes. CM upload returned `permission_denied`, and CM process capacity blocked a new preflight before it started. C166 remains the last verified CM installation. The earlier C168 submission is unresolved. C170 physical rendering, latency, signing and installation remain unverified. [Evidence and open work](c170-reader/README.md)

## C168 reader gutters, current UI and recovered transport

Published producer `254b083` pins Native UI `bd8190af` with 1,262 verified inputs and fixes missing gutters in simple authored-color newsletters. The original failing regression, compile failure, and corrected 63-test pass remain recorded. The latest-pin optimized APK and matching QA pair compiled and passed static checks; a QA staging disk failure recovered without rebuilding or changing APK bytes.

The exact 8,032,414-byte production APK transferred through the user-authorized DC cross-transfer route and was signed and independently verified on CM. C166 remains the last verified personal installation. The isolated QA pair was updated to C168, but personal C168 installation and physical qualification remain unverified. Earlier C166 first-open, ready-idle, and ART evidence establishes remaining latency and specific constructor work, with failed and unknown caller checks retained. [Exact evidence and limits](c168-reader/README.md)

## C167 reader fixes and recovered CM delivery

C166 producer `1a3e81e` is installed on CM with independent APK readback and preserved certificate, identity, data-container metadata and permissions. The explicitly authorized DC cross-transfer fallback recovered delivery; native CM upload itself remains unrepaired.

Published C167 producer `2e2a9b1` fixes missing reader gutters for narrowly recognized zero-reset stylesheets and repeated pending-header text assignments. All 89 affected host checks passed and both original targeted failures remain recorded. The optimized 8,032,414-byte APK and isolated QA pair built and passed static checks. C167 physical qualification and installation remain pending.

One actual C166 three-open run measured drawable bodies at 969/337/300ms at the observed 0.5× animation settings, with confirmed isolated-display cleanup. This establishes remaining latency, not production readiness. A later newsletter capture is unqualified after a caller change and lost inner evidence; read-only reconciliation found no owned display or QA activity. [Current evidence](c167-reader/README.md)

## C166 published Mail library and qualified cloud candidate

Email producer `1a3e81e` and shared UI `a4d89634` are published and independently
read back. The user-authorized Git credential import resolved publication. The
library now exposes the shared Mail section; Email verifies all 1,257 pinned inputs.
The optimized unsigned APK is 8,032,414 bytes, and its matching isolated QA pair
passed static qualification. All 53 selected host cases passed across the initial
run and two native-runtime storage recoveries. Eight header frames and four geometry
records match C165; the original failures remain preserved.

CM native upload and both forms of native text write still returned
`permission_denied`. Native read, ordinary Termux ownership/access, and a nonblocking
parent-directory lock succeeded. These results do not identify the installed helper's
failing operation or prove the upload and text-write failures share an internal cause.
No CM permissions, app installation or account data were changed. The last verified
personal installation remains `5337d0e`; physical rendering and latency remain open.
[Exact artifacts, publication, recoveries and CM diagnosis](c166-delivery/README.md)

## C165 newsletter theme and launcher candidate

Email producer `6f09862` pins shared UI `31d5ecc1`, preserves bounded authored
newsletter root classes, and replaces the stacked launcher mark with a single
folded envelope on the shared dark grain plate. It includes C164's compact reader,
prose gutters and bounded adjacent-message preparation. The optimized unsigned APK
is 8,032,326 bytes; the matching isolated QA pair built and passed static checks.
Focused host recovery runs and rendered comparisons qualify the recorded cases,
not physical WebView speed or whole-app readiness.

The last verified CM installation remains `5337d0e`. CM APK transfer previously
returned `permission_denied`, and cloud Git publication lacks authentication.
The separately reviewed Mail library section remains unpublished. No device action,
provider access, credential handling or migration occurred in this increment; those
account operations are outside the current goal. [Exact sources, artifacts, failures,
rendered evidence and remaining dependencies](c165-reader/README.md)

## C164 compact reader and bounded loading candidate

Email `27b3434` pins shared UI `f7846096`, adds readable prose gutters and shared
grain, compacts the reader header, retains adjacent sender metadata and bounds cached
HTML preparation. The optimized 8,032,430-byte APK and isolated QA pair compiled and
passed static qualification. Focused host checks and eight final native frames cover
light/dark, large text, RTL and narrow reader behavior; physical speed is unmeasured.
The shared Mail section is prepared separately and remains unpublished. CM still has
`5337d0e`: native APK upload returned `permission_denied`, while cloud Git publication
lacks authentication. No new installation or whole-app readiness is claimed.

Offline Thunderbird cache staging succeeded for three stores and 5,223 messages.
Converted copies remain private on CM; destination accounts/data and credentials were
not imported. The donor remains stopped. [Exact artifacts, failures, rendered evidence
and remaining dependencies](c164-reader/README.md)

## C163 local onboarding and folder candidate

Email `2df7791` removes the redundant initial Google shortcut, preserves manual and
imported folder choices, and recognizes unambiguous Outlook folder aliases. Fifty-three
focused host checks and exact optimized delivery/isolated QA builds passed. The delivery
APK is 8,073,033 bytes and passed independent static review. It is not installed;
the verified personal installation remains `5337d0e` below. Private Thunderbird staging
is incomplete and no destination account or cache has been replaced. [Exact artifacts,
original failures and migration limits](c163-onboarding-migration/README.md)

## Installed C162 reader, settings and MCP follow-up

CM has Email `5337d0e` with shared UI `342a6913`, version `0.1.0` and code `4`. Independent readback confirmed the signed APK and preserved package, certificate, app ID, first-install time, data-container identities and permission state. [Build, QA and delivery evidence](c162-reader-settings-mcp/README.md)

Physical evidence covers three plain-reader fast opens on debuggable QA, native dropdown Back, and a dark 2× plaintext capture. Folder and attachment fixture recoveries, optimized runtime, private-provider behavior and broader qualification remain open. The later reader pane candidate `4183146` is outside this delivery.

## C162 reader and graphics lifecycle candidate

Email `2047e5f` with shared UI `2157cd7` packages the reader pane and native graphics lifecycle changes. Its exact optimized unsigned APK and separate QA pair passed cloud static audits. Publication and physical QA remain pending after the CM upload returned `permission_denied` and cloud Git authentication was unavailable. The published and independently read-back CM installation remains `5337d0e`. [Candidate artifacts, scoped checks and transfer status](c162-reader-graphics-candidate/README.md)

## Previous C162 optimized delivery

CM previously ran Email `fe58144` with shared UI `ddf2ae19`, version `0.1.0` and code `4`. The signed package was independently read back after the in-place update. The existing certificate, app ID, initial install timestamp, data-container identities, permission state and foreground matched. Delivery preserves the C161 product defaults and offline access for existing demo accounts. [Build, delivery and scoped verification](c162-delivery/README.md)

`9c0f057` and the later MCP and folder-settings source through `4ef2cca` were outside that APK. The separate debuggable QA measurements do not qualify optimized runtime speed. Broader app and provider verification remain open.

## Installed C161 Archive save and recovery

Application producer `75c9bba` with shared UI `416229b` is published, installed on CM and independently read back. It preserves a same-folder manual Archive choice, guards it against stale automatic updates, and keeps Done focused and brings the Retry action into view after a failed keyboard save. The existing 51 selected cloud-local checks, 32 rendered PNGs and four geometry reports remain sealed; packaging did not rerun them. [Source, checks and rendered evidence](c161-archive/README.md)

The optimized APK passed static audits. Signing preserved all 767 decoded payload entries, and the in-place update preserved package, certificate, version, app ID, first-install timestamp, data-container identities and permission state. Account and message contents were not inspected. Physical rendering/latency, spoken accessibility, broader app qualification and private provider consent remain open. [Build, delivery and council evidence](c161-production/README.md)

## Installed C160 reader format recovery

Email application producer `35fbf33` with shared UI `416229b` is published, installed on CM and independently read back. Initial decoder failures offer persistent Retry, and failed plain-text re-extraction preserves the readable HTML of complete and partial messages. All 27 selected reader checks passed at this producer. A separate earlier Archive host check exercised nested folder-list scrolling on unchanged Archive paths and produced three reviewed frames.

The optimized APK passed static qualification. The update and readback confirmed the existing certificate, package identity, data directories and grants. Foreground matched across signing and installation, then differed at independent readback. The cause is unknown, and no UI action or restoration was attempted. Device rendering, latency, spoken accessibility and provider consent remain open. [Source, tests and delivery evidence](c160-reader/README.md)

## C157 reader feedback and recovery

Email application producer `4119171` with shared UI `416229b` was published, installed on CM and independently read back before C160. The reader now gives delayed native loading feedback, shows a visible numeric progress track and fill, and improves Retry focus and label contrast. It reuses fixed WebView touch capability across retained bindings and continues body delivery when the decrypted-subject cache write fails.

The optimized APK passed static qualification, and the preserving update and readback confirmed the existing certificate, package identity, data directories, grants and foreground state. Forty host checks passed across the scoped `02435ed` and `4119171` runs. The earlier stalled avatar check and other failures remain documented. Physical rendering, spoken accessibility, measured device latency and provider consent remain open. [Source, tests and delivery evidence](c157-reader/README.md)

## C153 reader recovery and accessibility

Email application producer `0b82ad4` with shared UI `f9d29bd` was published, installed on CM and independently read back before C157. Initial reader failures expose persistent Retry, failed remainder loads preserve readable partial mail, and CID attachment action lookup is deferred until needed. Host checks verified Archive keyboard paging and selected-radio focus, and the native text adapter preserves the error live region. The light and dark 2× error captures show the Retry control and transition to the blank loading child.

The optimized APK passed static qualification. The in-place update and readback preserved the existing certificate, package identity, data directories and grants. Foreground remained unchanged across those checks. Physical rendering, device latency, spoken accessibility and provider consent remain open. [Source, tests and delivery evidence](c153-reader/README.md)

## C152 shared UI update

Email application source `df945c0` with shared UI pin `f9d29bd` was published, installed on CM and independently read back before C153. The menu regression failed before the pin update because cancelled Enter still activated a row. It passed after the update, along with six checks covering menu behavior, Archive accessibility paging and software clipping. Three reviewed light 2× Archive frames preserved the expanded sheet while content paged.

The optimized APK passed static qualification. The update preserved the certificate, package identity, data directories and grants. Foreground matched across installation and differed at independent readback. No foreground takeover or app action followed. Physical rendering, device latency, foreground accessibility and provider consent remain open. [Source, tests and delivery evidence](c152-ui/README.md)

## C151 reader and sheet recovery fixes

Email `e788851` with shared UI `811bebc` was installed and independently read back on CM before C152. Initial decoder failures now leave loading through the error path, and absent plain text reaches the localized status document. Sheet accessibility/keyboard paging stays within its content, and software viewport clipping prevents text painting over the handle. The checks include 32 reader cases, 47 shared paging tests, a failing/passing parent-draw comparison and four final host cases with 19 reviewed captures. The optimized APK passed static audits; installation preserved certificate, app identity, data directories and grants. [Exact failures, passing checks and delivery evidence](c151-reader/README.md)

C151 was the installed baseline for C152. Its test scope and limits are retained in the linked evidence.

## C150 launcher icon

Email source `02cca526` was installed on CM with a new folded-envelope vector on the actual shared Reverb dark plate. Android API 28/35 host renders passed in light/night mode, with a separate themed-icon silhouette. Independent review found the mark legible at 24 px. The locally optimized artifact passed static audits; signing, in-place installation and independent byte readback preserved app identity, data directories and permissions. The source was published by ordinary push. Physical launcher appearance and the broader UI/performance/provider limits remain unqualified. [Rendered previews and delivery evidence](c150-icon/README.md)

The older installed-package statements below are historical and superseded by C152; their unresolved checks remain open.

## Installed C149

CM now has Email source `134a11d` with shared UI `51de63ca`, signed by the existing key. Package, version 0.1.0/code 4, app ID, permissions and data directories were preserved. Plain-text gutters, AMOLED-black page backgrounds, retained theme backdrops, reader lookahead and off-main contacts are updated. The follow-up passed 67 host cases, and the optimized APK passed static and install checks. Device latency, foreground flow/accessibility qualification and account authorization are still open; no account credentials were copied or mail sent. [Current evidence](c149-reader/README.md)

The prior C147 installation-pending status below is superseded by this preserving installation. Its historical test limits remain.

The C148 local Archive sheet check adds one host test pass and six captures. Selection colors and scrolling to Done during a large-text save error remain unqualified after visual review. Product source and signed C147 APK are unchanged. [Evidence and limits](c148-archive-host/README.md)

## Published Candidate 147 and local follow-ups

Email remains **0.1.0**, code **4**. Published application producer
`cc82def0a3beb7c9ae41e15d1b4c74bcf6519841` uses shared UI
`eeaec693da26d192d577942fd4df0da8bb497e03`. Development and all compilation
now run in `/workspace`; DC/RD work is stopped at the user's request.

The shared update fixes the parent-drawn rounded avatar. The earlier
library increment passed two selected host cases. Three archive recovery
regressions failed on the baseline and passed after correction. The final
source passed all 13 selected archive, reader, generation and draft cases.
Optional reader cache-file stat and open no longer delay delivery of the
loaded message. This is a tested ordering guarantee, not a device timing result.

The optimized production APK and separate unminified visual pair built and
passed their recorded static checks. CM signed production with the existing
certificate and preserved all 762 payload entries. C51 remains the installed
personal app: the new signed APK awaits confirmation that CM is free for the
final update and UI check. No new on-device execution has occurred.

The visual pair's fresh local QA certificate differs from C145's, so it cannot
replace that QA installation in place. Corrected hardware avatar rendering,
2× text and live-keyboard behavior, spoken accessibility and ordinary 1×
opening times remain unverified. Live-provider validation still needs a
compatible grant and any required private destination sign-in/consent.
[Full C147 record](latest-increment.md#candidate-147-and-local-follow-ups)

The earlier checkpoints below preserve their original evidence. Their pending
statuses are superseded by the current record, including C145's observed
hardware avatar failure.

## Published Candidate 145

Email remains version **0.1.0**, code **4**. Email main contains C145
application source `d9b9e7a8463cf2e0e7b6cb32e3b4e7e61d6b7ebe`, pinned
to SmallThingz `a10ad7493871642d1495bc607459483b38247f31` with 1,149
tracked inputs. Four focused host tests, the foreground generator audit,
and the optimized visual and production APK audits passed. CM verified
the C145 signed APK in signing-only preparation. C51 remains the last
verified personal installation.

One replacement request with the reviewed QA operator is queued. C145
physical qualification and personal installation remain open. Avatar
compositor rendering, full-screen 2× rendering, spoken accessibility
and ordinary 1× timings remain unqualified.

The exact donor release and Email debug APKs use the same Google issuer
with different public client IDs and redirect URIs for fresh requests.
The stored grant remains unverified. Any needed fresh destination
authorization requires private sign-in and provider consent.
[C145 verification record](latest-increment.md#candidate-145-verification)

## Published Candidate 144

Email remains version **0.1.0**, code **4**. Email main contains the
published C144 application source, `9dcf4eb48ea01a32e05bc200620e32f9aa6c6b76`.
Its exact SmallThingz pin, `ce14e6dfd6f27579a84b9fd5153f1d5e6bdda7ab`,
is published on shared main. Both source fast-forwards were verified.
Two focused C144 host cases passed, and the C144 optimized visual pair
and unsigned production APK passed host audits.

CM signing-only preparation verified the C144 APK. The last verified
personal installation on CM remains C51.
Physical QA still requires access to the
user 22 package inventory and a compatible successor admission path.
Full-screen large-text rendering, recipient avatar compositor behavior,
screen-reader speech and ordinary 1× opening time remain unqualified.
The donor's effective OAuth registration, client and redirect compatibility
and any needed fresh private provider consent remain open.
[C144 verification record](latest-increment.md#candidate-144-source-publication)

## Candidate 143 qualification checkpoint

C143 `47048f02f656a0c6d3a0e4621f6919415a2fe90a` was the local signing
and qualification producer while Email main remained at Candidate 136,
`83c57ab4f46524ebbb99f18c2bb0acfaefb30746`.

C143 passed four focused Robolectric cases. They cover the Compose
encryption control and its accessible states, single body measurement in
Settings and Account Settings, and the resolved fonts of both toolbar
headings at the tested scales. A separate NativeChip JVM regression
recorded two unwanted checkbox glyph inflations on its baseline and none
on the merged library pin. The exact C143 visual pair passed host package,
resource and linkage checks. The C143 unsigned production APK passed
host qualification and CM signing-only preparation completed. Full-screen
2× rendering, device accessibility and opening-time changes remain open.

The separate C137 NativeUI regression baseline first-install stopped
before action. The ADB shell could not read required package inventory
for user 22. C143 had no physical dispatch. Both turns released
without device mutations. The recorded animation scales were 0/0/0.5,
outside the ordinary 1× timing conditions. Those device limits also apply
to C144. The donor's exact
public OAuth registration and existing session validity remain unverified.
The original six functional reviewers are unavailable and have no final
votes on this checkpoint.
[C143 verification record](latest-increment.md#candidate-143-local-verification)

## Stabilization on 25 November 2026

Candidate 51 passed 58 focused host tests and eight optimized device scenarios.
Reviewers inspected 14 screenshots. The report identifies the shipping artifact,
the two carried SQLite checks and the limits of device coverage.
[Stabilization report](stabilization-2026-11-25.md)

Candidate 51 was installed on CM with its original signer and existing
data directories retained. Its source was published to `main`. The report
and evidence additions for that checkpoint changed documentation only.

## Historical Candidate 36 delivery

The personal app was updated in place to the signed Candidate 36 build from
`1b1f5a02b1b26b23613aca7b0d01e8ea6339960a`, version **0.1.0/code 4**. The
13,414,504-byte APK matched the installed bytes. The signing certificate,
existing application UID, first-install record and data directory identities
were preserved. The personal app was not launched during verification.
[Delivery record](latest-increment.md#delivery-record)

Candidate 35 passed 27 targeted app host cases, 118 library host cases and
six private-device checks. Across four matched optimized pairs the candidate
reached a visible reader document about 120 ms sooner at the median. Scroll
frame times did not improve. Candidate 36 retains the same production code.
[Verification evidence](latest-increment.md#current-checkpoints)

The Candidate 26 host cohort recorded 906 passes and two skips across
three runs. It includes 378 cases reported by up-to-date Gradle tasks.
The historical installation and isolated checks are recorded below.
[Current verification](latest-increment.md#current-checkpoints)

## Previous shared dropdowns and composer fields

The optimized FOSS debug app built from `5475cae35052` was installed on CM as
version **0.1.0/code 4**. The update preserved its signer, UID, first-install
record and data directory identities. The signed APK is **13,275,570 bytes**.

General and account settings,
setup, server settings, debug notifications and Compose From use the shared
SmallThingz dropdown for single-choice lists. The shared Email package also
provides composer fields and recipient rows. Sender values wrap, and the From
field has more room on narrow screens. At the final source revisions, all 34
focused Email host cases, all 20 Email device runs and both library demo runs
passed. The physical tests used 224 and 360 dp widths. [Verification record](shared-email-dropdowns.md)

## Previous screen, dialog and Compose consistency

Email remains **0.1.0**, version code **4**. The optimized build from
Candidate 10, `9bd8a698c7671e2bae5eceba512c1aff0daca4e4`, tree
`73b5023bfbead911f23a9cc3a5b93934eab7de2a`, was installed on CM. The signed
APK was **13,247,533 bytes**. The update preserved the signer, UID,
first-install timestamp and app data directory identities. The app was not
launched for QA.

Compose uses native joined Subject and recipient fields and a clean body edge.
The drawer and reader adapt to narrow viewports. Settings use consistent folder,
identity, and dialog controls, with retry feedback for Special Folders and
sender validation before Save. Notification actions hand drag input to the
list's drag helper. Setup, validation and import use shared native
page, toolbar and status components. Shared modal styling now reaches reader
context actions, recipient popups, archive setup, destructive confirmations,
credential and certificate prompts, and dialog close controls and footers.

The physical review covered Compose fields and recipient popups, the reader’s
native link menu, archive setup, quote editing, account/avatar confirmations
and synthetic certificate and credential sheets. Account Name, Compose and
Archive setup passed at 224 and 360dp on the isolated build. The QA packages
were removed from DC and its existing accessibility inversion was preserved.
The final Account Name host checks passed, including draft and selection
restoration. For exact revisions,
artifacts and unexercised states,
see the [UI consistency verification](ui-consistency-audit.md) and
[modal theme coverage](ui-modal-coverage.md).

## Previous account settings, folders and Agent access

Email remains **0.1.0**, version code **4**. The installed optimized FOSS
debug app was built from `85a216f64d29`. Its signed APK is **13,218,863 bytes**.
CM received an in-place update with its signer, UID, original first-install
record and data directories preserved. The personal app was not launched for QA.

Account settings now has a centered avatar, separate color and edit actions,
roomy mode choices and consistent editor padding. Mail and Privacy contain
their related settings; removal is a toolbar action with confirmation.
Manage Folders and Agent access use the shared theme. Opening the active mail
marks it read while preloaded neighbors remain unread and manual unread wins.

The candidate passed 203 focused JVM cases and an overlapping 13-case avatar
follow-up. Physical DC checks covered the actual settings routes, editor and
destructive-action cancellation, and selected-versus-preloaded read state.
DC's Android 16 accessibility color inversion prevented a normal light-palette
capture; that device preference was preserved. No new speed benchmark is claimed.

The [account settings verification](account-settings-avatar-access.md) records
exact revisions, artifacts, tests and the light-capture limitation.

## Previous menu, search and reader follow-up

Email remains **0.1.0**, version code **4**. The installed optimized FOSS
debug app was built from `1c82d8d92249`; its production changes are
`d7726f8230a7`. Later changes add test diagnostics and verification records.

Menus now use matching semantic icons and normal ink for non-destructive
commands. Search has a flat inline field and correct screen expansion/focus
handling. The reader avoids duplicate document loading and unnecessary
completion/fade gates.

All 64 focused JVM cases passed, and the optimized package and static
serialization audits passed. Runtime testing used the DC-connected physical
ADB device; CM received the final signed installation for user review.
In the same synthetic visual-debug reader comparison, median verified settled
body latency improved from 1,068 to 741 ms on fresh-process opens and from
755 to 472 ms on same-process reopens. This does not measure the optimized
variant, live downloads or all message types.

The signed installed APK is **13,194,125 bytes**. Its signer, UID, version,
first-install time and existing data directory were retained. The source is
published on the sole remote branch, `main`.

The [follow-up verification](menu-search-reader.md) records exact revisions,
artifacts, UI evidence, failures, raw timings and remaining limits.

## Previous mail navigation and settings increment

Email remains **0.1.0**, version code **4**. The installed app was built
from `df2d255ac4`. The optimized FOSS debug build and packaged APK audit
passed.
Twelve isolated physical fixtures exercised Inbox, sort, drawer, reader,
general and account settings, dropdown options, retained list restoration
and mailbox privacy. The three corrected JVM test classes passed 31 cases
with zero failures, errors or skips.

The signed optimized debug APK is **13,189,802 bytes** and installed
successfully over the existing package with the signer, UID, version and
first install time retained. The isolated QA packages were removed after
preserving their evidence. GitHub has one remote branch, `main`, and
18 archive tags preserve the former branch tips.

The isolated private display did not expose an accessibility service root.
No live provider login, real mail sends or same-device baseline performance
comparison occurred. The historical serialization replay requires its
producer APK and compiled verifier, which were absent.

The [mail navigation and settings increment](latest-increment.md#previous-mail-navigation-and-settings-increment) records build, tests, artifacts,
device verification and their remaining limits.

## Previous qualified increment

The application revision built in the previous increment was `b41b3dbd`.
The later commits in that increment updated dependency baselines and
documentation. The version was **0.1.0/code 4**.
All five APK assemblies passed across the QA/main phases; full release lint
passed with zero errors, 4,087 warnings and two hints.

The signed release is **7,619,047 bytes**. The **13,144,044-byte** signed
optimized debug passed its actual Java/nested-Bundle compatibility proof and
was installed on CM with the same package, certificate, UID and version.
The update did not clear data or launch the personal app. All eight QA packages
were verified absent afterward.

Root and council accepted the final Interaction capture: the two navigation
choices fit as native dropdown rows. This was a dark 360×504dp/font0.9/en-AU/API 36
static check, not popup execution or full UI coverage. Back centering was fixed
in `3705e1b8`; `4894cc1` supplied crisp dropdown chevrons and shorter copy.
Earlier evidence remains tied to its revision:

- `4a1cf067`: six reviewed captures passed (Home, mailbox privacy, Display,
  Interaction, later Google OAuth and initial Google entry). Two main-Settings
  settling attempts and one Motion capture failed.
- `4894cc1`: four static captures passed. Main Settings, Display and later
  Google OAuth were visually accepted; Interaction still needed the final
  dropdown change. Its interrupted main build has unknown exit/full-lint status.
- `b41b3dbd`: one actual Interaction invocation passed and its appearance
  was accepted; other screens were not relabeled as current-revision runs.

The [historical Google and settings increment](latest-increment.md#historical-google-and-settings-increment)
records the corresponding receipts and limits;
the [settings ledger](settings-simplification.md) lists removed, automatic
and moved controls. Licensing, compatible backups/current-format data and
requested OAuth identities remain preserved. Live Google completion, complete
UI/animation coverage, all open bugs resolved and performance gains remain
unverified. Historical evidence below retains its original labels.

## Historical qualified baseline

Baseline snapshot: 2026-11-23. Its source is
`bf2c77bca2e0d1b5764d167477920b64526a3c02`. Email remains **0.1.0**, version
code **4**, application ID `app.smallthings.email` (`.debug` for the debug app).

## Actual artifacts and bounded runtime proofs

| Artifact | Signed bytes | SHA-256 |
| --- | ---: | --- |
| Optimized release, `bf2c77b` | 7,664,047 | `aa4d1fa9431bf122c248db0a123c0b1e9846f90646a7ffec017a9a669b6eeb31` |
| Optimized debug, `b174a3c` | 13,172,632 | `f142f59c9723cc814fc161957c73c2379adf3745935195d1f9311acb2db83796` |

The release assembled with `lintVital` successfully; this was not an explicit full `lintFossRelease` run. Its unsigned APK is 7,654,895
bytes, SHA-256 `63597e2e5331e6b58e23b7a48661adc3f01513bde86e210f31f4a307a00d0830`.
Package/version, exact registered callbacks, required legal assets and dependency/
DEX/mapping checks passed. Signing retained the existing certificate and every
ZIP entry payload. Production and instrumentation inputs are equivalent across
`b174a3c`, `9e054b4` and `bf2c77b`; keep each APK's actual build label.

Both signed artifacts independently passed the unchanged old-producer proof:
eight Java recipient cases, four crypto states and the real nested Bundle/Parcel
boundary with actual CREATORs and consumer class loaders. Debug checked two
identity-field layouts; release used the explicit R8 mapping branch. This does
not exercise Application/Activity/View lifecycle, live-provider authentication
or personal app data. The source fix pins Recipient's existing serialization ID
`292286503460938408L` without adding instance fields or weakening keep rules.

Release proof:
`build/release-serialization-compatibility-stage/bf2c77-release-proof-1/final-summary.json`,
SHA-256 `fdcb02174d047ec51644c9159410f87b7f9916731aa91770a054ea25e63b4682`.
Debug proof:
`build/release-serialization-compatibility-stage/b174-debug-proof-1/final-summary.json`,
SHA-256 `05f084304949e056535df8c210bb74ab5792efe57a4eb5f84f3e744ebdd63720`.
At that baseline, visual and MCP APKs were signed and their plans source-cleared but uninstalled. No fresh physical captures or personal-app update had occurred then. The latest increment records subsequent app installation; later bounded visual results are recorded above. The unexplained historical process -9 is not a
new confirmed product defect. Earlier `27633fb` proofs remain historical evidence.

## Applied source and licensing

- SmallThingz Native UI and Android Views replace the old UI dependencies.
  Actual graph, defined DEX and original R8 mapping checks found none of the
  checked Compose, Glance, Material or NavigationUI families. Named telemetry/
  reporting SDK checks found no matches; this is not a universal assertion
  about every third-party dependency's behavior.
- The applied **103-path settings/privacy integration** includes 31 settings/
  notification paths and 72 per-mailbox privacy paths. Display and Interaction
  are direct entries; accounts, Backup, Import/Export and MCP remain. Help,
  Support, About and promotional surfaces are removed. Settings requirements
  have independent source clearance; full device behavior remains unverified.
- All six council production findings have reviewed fixes: OAuth attempt
  generations (`4b7c05d0`, explicit-super compile correction `b174a3c`), bounded
  semantic MCP read snapshots (`4bfe9a41`), three backup preferences/schema 116
  (`28d342`), initial-focus/drawer admission (`5074`) and the worker guard
  (`80e72`). The rejected full-MIME MCP allocation candidate was never applied.
- Per-connection MCP read/draft/edit/send/delete allow/ask/deny enforcement is
  implemented. No real email was sent. Synthetic checks do not establish every
  personal-account or end-to-end provider behavior.
- Root LICENSE/NOTICE, native-library and required dependency texts remain exact.
  The release retains 19 explicit `assets/legal` files and the adapted NavigationUI
  license. Five retired notices remain historical source archives. Original
  CRLF/trailing spaces, including jutf7 and Commons Lang, are intentional.
  Legal attribution, requested original OAuth registrations/client identities
  and compatible `.k9s`/`k9settings` tokens are retained exceptions to branding removal.

## Focused qualification and historical failures

The final qualification is **193 distinct cases: 193 passed, zero failed,
zero skipped**, independently cross-checked against 20 XML files. It combines
selected cases from three executions with equivalent production/instrumentation
inputs, not three full-suite runs or an inferred pass for absent tests:

| Execution | Actual result and interpretation |
| --- | --- |
| `b174a3c` Phase B | All four APK assemblies passed; command exit 1. XML: 157 passes plus one initialization failure. 36 intended bodies were blocked. |
| `9e054b4` affected retry | 36 cases: 35 passed, one failed. Unit-fixture follow-up retained production equivalence. |
| `bf2c77b` A2 | Release assembly/`lintVital` and the exact remaining test passed; overall exit 0. Deduplicated qualification now covers all 193 intended cases. |

The first batch's passes include 48 motion, 19 OAuth, 20 account-setup,
32 validation, one DI and 37 MCP executor/runner cases. The 36 blocked bodies
were 27 backend, six backup and three debug-worker tests. Historical failures
remain recorded; the passing qualification selects actual successful case
results after fixture fixes. No complete UI, all-bugs-fixed, faster startup,
lower memory use or successful live Google/provider flow is claimed.

Older executions remain separate: `06d2f37` 41 pass/1 fail; `c7b5836` OAuth
retest 1/1 pass and navigation/motion 31 pass/44 fail; `27633fb` 45 motion setup
failures; `ca44aa49` 19 pass/35 fail (all nine privacy cases passed); `64f5ddbf`
48 pass/3 fail across 51 actual cases, not the forecast 50. The initial `bc16b19e`
release attempt exited 1 on an OAuth compile ambiguity and produced no APK;
the two explicit superclass calls in `b174a3c` corrected it.

Final CM bundle: `build/termux/evidence/rd-release-bf2c77b/`.
Completed receipt SHA-256:
`7bdabd7b7ef63c33bb18e173ea9ef8a4b6d0f5b2892fedf048646ce7dddffe33`.
Qualification receipt SHA-256:
`e9c36a20ac6c9ef17df497219fe44aec245b305ffb995ec3443e1a2a563a9566`.
Equivalence receipt SHA-256:
`6154a8d2236fd65174514f113c4d6f5668f1d54dcad75ba43e24de65f555af2f`.
Audit receipt SHA-256:
`1567d4628ef1f7c72e108296419bc1aabf778f24dcb41ef22387b03c6253eb65`.

## Upstream issue accounting

The preserved upstream snapshot contains **1,078 open reports**, including
enhancements. Its current ledger has **1 locally verified fix** (#11893),
**6 with focused tests passed but remaining device/account-flow gaps**
(#11939, #11907, #11757, #11656, #9077, #8532), **7 investigating**,
**2 not applicable to this fork**, and **1,062 deferred** (434 enhancements and
628 unreviewed reports). Removed features are not counted as fixes.
Local port defects, including recipient serialization and callback routing, are
separate from those upstream counts. See [UPSTREAM_BUGS.md](../UPSTREAM_BUGS.md)
and its per-issue evidence; historical executions are not rewritten as current
passes.

## Size, source scope and remaining comparison

[APK_SIZE.md](APK_SIZE.md) records artifact measurements. That historical unsigned
release's largest compressed contributors are resources (3,711,821 bytes,
48.49%) and DEX (3,455,581 bytes, 45.14%). All four ABIs and locales remain.
Its total unsigned and signed sizes equal the earlier `27633fb` release despite
2,224 more payload bytes and less ZIP overhead; no size improvement is inferred.
The original 27 reference has not produced a qualified comparison artifact. A same-source optimized
upstream/fork comparison and speed/memory measurements remain unavailable.

The [bf2c77b source report](source-footprint-bf2c77b.json) counts 2,236 tracked
Kotlin/Java files, 7,763,938 bytes, 193,910 physical and 169,113 nonblank lines.
Relative to the recorded upstream base: 567 fewer files (20.228%), 577,163 fewer
bytes (6.92%), 29,010 fewer physical lines (13.014%) and 25,968 fewer nonblank
lines (13.311%). The unchanged Git-blob filter excludes external native UI,
resources and test-only source sets but includes test-support `src/main`.
Counts match the preceding fixture-only revisions; they are not APK, reachable-
code or performance measurements.
