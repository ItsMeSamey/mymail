# Current verification increment

## Renderer source verification

Commit `bc8266461fb2` exposes the Mail renderer under `native/mail-renderer`. The normal Gradle generator produced the shipping AAR (SHA-256 `a68f79fe81cb6beb3e7170e7d3d5a9ad111c1d61052d5712f5603416b4233811`). The next invocation reused its configuration and reported the generator up to date. The assembled FossDebug APK contained the same renderer bytes as the installed release for all four ABIs. All 68 freshly compiled Java classes matched. The decoder accepted 12 matching native outputs and rejected each truncated counterpart. CM remains on the installed checkpoint below.

## Installed checkpoint e3fdea6c

CM installed signed ARM64 `e3fdea6c` over `62fcf3ee`. The installed SHA-256 is `6b5e5d2bacfb2851e4d540c3d1b76840ba65af671e6a811c8f0179fc3b1307a3`. The enrolled certificate, UID 10842, checked data metadata and 14 OS grant rows matched. Personal Mail remained closed and CM retained the signed 62fc APK for rollback. The receipt is `accepted-build-delivery/integrated-e3fdea6c7df0/cm-operator-closure.json`.

The normal Home chooser uses the portable runtime for account and folder selections. Storage uses it for chart and legend presentation, category actions and byte reconciliation. IMAP delegates command planning to the Mail Rust crate before writing to the connection. Host checks exercised synthetic streams, mounted Home and Storage screens, a change of classification during a press, and an authenticated MCP session. An unavailable attachment provider initially produced zero. The correction restored unknown size and passed all ten tests in the affected class.

Gradle generated three shared UI bridge sources and the legal notice from pinned portable source `12a652da`. Each of the four ABIs has one aggregate library. The optimized ARM64 and universal APKs measured 9,176,633 and 15,500,607 bytes, up 402,871 and 1,502,308 bytes over 62fc. All eleven JNI definitions retained executable DEX callers. Both artifacts resolved the 265 setup and 212 Storage summary strings checked across 53 locales. Source and package receipts are under `retail-composition-62fc/` and `adversarial-dec03/retail-native-62fc/`. Device UI, newsletter latency and physical IME checks have separate evidence.

## Earlier checkpoint 62fcf3ee

CM installed the signed ARM64 build of `62fcf3ee` over `bb3e7c21`. The installed SHA-256 is `2e718384141adbd28a60ff3cfba6e387739455f8585cb7326b3b156c23fd7b4b`. The enrolled certificate, UID 10842, checked data metadata and OS grants matched. Personal Mail remained closed, and CM retained the signed bb3e APK for rollback. The receipt is `accepted-build-delivery/integrated-62fcf3eee5b8/cm-operator-closure.json`.

Setup and the server form share Latvian and Norwegian Bokmål strings for the password field and both visibility actions. Stock returned English in Android configuration tests for lv, nb and nb-NO. The six focused app checks passed on this exact release tree, including all three configurations, the mounted Arabic setup screen and two reader compatibility checks. Both optimized resource tables retain the 53 supported locales and resolve all 265 expected setup labels. In each APK nb-NO inherits the generic Bokmål strings.

The renderer shares parsed legacy-table declarations within a single document, retaining up to 1 KiB of key text. All four stock Android libraries reproduced byte for byte before the paired builds. The native suite passed 19 cases, and 102 wire comparisons and 54 recovery requests matched. Earlier resident Linux trials reduced small-class allocation from 394,144 to 379,712 bytes per Exa render and from 178,336 to 173,728 for Vercel. Resident Vercel CPU medians fell in both runs. The second fresh-process Vercel series instead rose from 1,410.4 to 1,538.5 µs. Physical Android first-glyph and end-to-end latency remain open.

With the other bb3e inputs fixed, the renderer added 544 packed bytes on ARM64 and 3,192 on universal. This release also changes localized resources. Its optimized ARM64 and universal sizes are 8,773,762 and 13,998,299 bytes. The release evidence is under `adversarial-dec03/retail-setup-back-d51c/`.

The private predictive Back candidate for Settings reproduced an AppCompat child-ownership exception on restored filter collapse and failed an intermediate General Settings search transition. Further tests are pending. The portable native chart and Reverb experiments also remain separate from installed Mail.

## Earlier checkpoint bb3e7c21

CM installed the signed ARM64 build of `bb3e7c21` over `ead1bc67`. The installed SHA-256 is `9d061d9f40f4e401624e8651445fbdff880d7c6b8279603f75bc4686b4bbd3a1`. The in-place update retained UID 10842, the enrolled certificate, checked app-data metadata and OS grants. Personal Mail remained closed, and CM retained the prior signed APK for rollback. The receipt is `accepted-build-delivery/integrated-bb3e7c216826/cm-operator-closure.json`.

A user who tabs to Undo can focus it or hold Enter across the original deadline without losing the action. Leaving the action or cancelling the press resumes the remaining timeout. The ordinary two-button Android focus control passed. Five registered host cases reproduced the premature dismissal or deletion on stock. The corrected notice passed all 25 tests, including single activation, cancelled key release, ordinary expiry, replacement, detachment and deletion-owner callbacks. These checks used a visible API 28 host window. Physical keyboard behavior remains unverified.

The normal Debian delivery entry ran resource compilation, R8, release lint and packaging in four separate JVMs. The R8 mapping stayed unchanged through lint, and packaging reused the R8 output. Both optimized APKs passed the dependency, notice, manifest, resource and native alignment checks.

## Earlier checkpoint ead1bc67

CM installed the signed ARM64 build of `ead1bc67` over `b5ba4436`. The installed SHA-256 is `0c00ef6a579f58832f6cef7d6e0ca82e4f39e0cc49a877d32b45d9a2e5686133`. The enrolled certificate, UID 10842, checked app-data metadata and OS grants matched before and after the in-place update. Personal Mail remained closed and CM retained the prior signed APK for rollback. The receipt is `accepted-build-delivery/integrated-ead1bc67691d/cm-operator-closure.json`.

IMAP and POP now count distinct remote IDs in a set and classify accepted messages in their original order. POP retains exact string comparison for opaque IDs. The same 27 registered protocol tests passed on stock and candidate. An additional 48 synthetic full-protocol cases per build covered duplicates, opaque and colliding IDs, date cutoffs, and enabled and disabled remote deletions. No live provider was used.

For 5,000 distinct remote IDs plus one duplicate on OpenJDK 21, median managed allocation fell from 513,336 to 398,104 bytes per IMAP poll and from 396,872 to 321,656 bytes per POP poll. The medians summarize 27 sample means per workload across three fresh processes. Median calling-thread CPU fell from 372.5 to 343.5 µs for IMAP and from 223.0 to 203.9 µs for POP. The opaque POP subset used 8.3% fewer bytes and 1.9% more calling-thread CPU. Android heap residency and provider latency remain unmeasured.

The optimized ARM64 and universal builds passed release lint, R8, dependency, manifest, resource and native alignment checks. The private Android account-chooser tester separately passed compiled window and package ownership checks. Physical execution remains pending.

## Earlier checkpoint b5ba4436

CM installed the signed ARM64 build of `b5ba4436` over `e56bdc78`. The update retained the enrolled certificate, UID 10842, OS grants and checked app-data metadata. Personal Mail remained closed and CM retained the previous signed APK for rollback. The installed SHA-256 is `bbfb2521b4000208f005d602c1a851661cd17b4103687941274e78ec4f28090f`. The receipt is `accepted-build-delivery/integrated-b5ba443651dc/cm-operator-closure.json`.

Both optimized APKs resolved all 265 expected onboarding strings across 53 locale configurations. The mounted Arabic setup screen exposed the translated email and password hints, both password visibility actions and Retry through Android accessibility. Six generic Latvian and Norwegian Bokmål password labels still use the English fallback.

The Storage category heading fits on two lines at 320 dp and double text size in English and Arabic. The standard-size title remains on one line. The Arabic category and retry screens keep the original filenames, and local-copy removal has its own confirmation. Twelve folder action tests passed, including mixed-account selection, colliding folder IDs and a stale result after a replacement picker opened.

The reader reuses a gradient contrast calculation for repeated matching text and backgrounds. In the 256-element host fixture, allocated bytes fell from 513,416 to 25,856 and thread CPU from 1.156 ms to 0.130 ms. The physical V3 paint comparison separately verified the earlier invalid-direction and partial-coverage repairs in Light and Dark. Its package predates the neutral-surface change. The current paired timing APKs are sealed. Device admission stopped before installation, so selected-message tap-to-visible-glyph latency remains unmeasured.

Release R8, lint, dependency notices, native alignment and both optimized package checks passed. The shipping account picker and Storage views retain their Kotlin implementations. The portable UI library separately published Common Select at revision `67d73b8e` after host ABI and Android cross-link checks. The private minified native menu added 367,678 bytes to its matched ARM64 control. The native preference experiment reduced managed allocation but increased host save time for each of the three workloads.

## Earlier checkpoint e56bdc78

CM installed the signed ARM64 update over `1ad67158` with the enrolled certificate. The installed SHA-256 is `2e9bfff1af139ae36f7d3f8fd55a971119d1e286373524fcdfa8b47913d97c32`. The in-place update preserved UID 10842, checked app-data metadata and OS grants. Personal Mail remained closed. The receipt is `accepted-build-delivery/integrated-e56bdc786702/cm-operator-closure.json`.

The geometry repair backs text where a partial or offset gradient leaves it exposed. The neutral-background correction uses the selected theme surface in the exposed area. All 25 geometry and projection cases passed on the host, with a separate paired check reproducing the missing backing. A second paired projection check reproduced and verified the neutral-surface correction. The isolated V3 Android paint package predates the neutral correction.

All six focused Storage and preview controls passed. The Arabic inspection dialog labels its Select action and distinguishes removable and protected items. The policy dropdown shows localized warnings and amounts. The grouped message preview exposes the visible count once to accessibility. On the double-text-size warning screen, some category and empty-state labels still appear in English, and the toolbar title truncates.

The ordinary three-phase Debian delivery entry compiled resources and Kotlin/Java, ran release R8 and lint, and packaged optimized ARM64 and universal APKs. The release retained the enrolled package identity, native payloads and checked resource configurations.

The Android account picker and Storage screens continue to use their shipping Kotlin implementations. Comparative host tests rejected the proposed native preference batch on cost. The native menu and inspection experiments remain private. Selected-message tap-to-visible-glyph latency and a separate repeated-gradient planning optimization still require their own qualification.

## Earlier checkpoint 1ad67158

CM installed the signed ARM64 build of `1ad67158` over `292bd3d1` using the enrolled certificate. Package UID 10842, version 0.1.0 (4), checked OS grants and app-data metadata matched before and after the update. Personal Mail remained closed, and CM retained the previous signed APK for rollback. The installed SHA-256 is `7036a0d0e68725a9ca639d159a1233d2b835400e7c8ea305efc2a8531ea35698`. The receipt is `accepted-build-delivery/integrated-1ad67158fa85/cm-operator-closure.json`.

Three source-bound host runs covered this release. All 31 Compose sender, Settings Back title, IMAP and POP3 sync checks passed. All nine early-image recovery and ownership checks passed. Four selected-reader checks passed for reusing a completed neighboring projection only when the current selection, content and policy matched. These runs did not measure physical tap-to-body latency. Keyboard Undo still has two unresolved focus controls and its proposed change is outside this release.

The normal optimized build fully compressed the universal APK once, then aligned the ARM64 split with the Android SDK. All 629 compressed ARM64 entry streams matched the corresponding universal streams. Release lint, runtime dependency inventory, manifest comparison, resource configurations, native alignment and signing passed. The native Storage inspection consumer and merged reader gradient are separate experiments. The shipping Android account picker uses Kotlin; the portable menu library has independent host controls.

## Earlier checkpoint 292bd3d1

CM installed the signed ARM64 build of `292bd3d1` over `f1ae34cb` using the enrolled certificate. Package UID 10842 and the checked package metadata and OS grants were preserved. Its signed APK SHA-256 was `6b97a13a5e1f4147f58b4dd18e16eb08b401ce153ffbc86c7d5d61d8cfce0bc7`. The in-place installation receipt is `accepted-build-delivery/integrated-292bd3d16355/cm-operator-closure.json`. Private message rows were not opened during this update.

The portable menu library at `2ce3a06` passed 24 host tests. The Android Mail release above uses its existing Kotlin picker.

## Earlier checkpoint f1ae34cb

CM installed the signed ARM64 build of `f1ae34cb` over `3d783711` using the enrolled certificate. The package retained UID 10842, its existing app-data ownership and checked OS grants. Personal Mail remained closed. The operator did not open private databases or count their rows during this update. The signed APK SHA-256 was `f168569bd2919ca5efab13bb9a1d42d4de6ea6e0127a203d372281363909272f`. The installation record is `accepted-build-delivery/integrated-f1ae34cb3082/cm-operator-closure.json`.

## Earlier checkpoint 3d783711

CM installed the signed ARM64 release from 3d783711 over 806e5425. The package retained UID 10842, the enrolled signing certificate and the checked package metadata and OS grants. The signed APK SHA-256 was f3246b051eb242b18d5bbfa4fa3b9c51b3c3b4c83b5840cee67deb8ab773d584. The fresh synthetic ART run 6e08269d94c1404fa7466457a392a179 (native-chain receipt 47f44c91) completed all five phases against the optimized candidate. The earlier c133 attempt has incomplete terminal evidence.

## Earlier checkpoint 806e5425

As of 2026-12-04, personal CM has Mail `806e5425e25fb55d7fc395622c9d6fa46d471502` installed by ordinary in-place replacement. The signed arm64 APK for `app.smallthings.email.debug`, version 0.1.0 (4), is 8,763,138 bytes, SHA-256 `2ac20c6c7db44e37df16f06a914945f43f291969c5ec68dbf1beab495569fea0`. Signing verified the enrolled certificate, 628 payload entries and 16 KiB native alignment. Optimized arm64 and universal packaging passed. The source uses mail-store schema 92 and SmallThingz UI `cbafb22be7ea37ac2d81f6ab1d181abdd85a8b51`, AAR SHA-256 `ae16bf219db5132ecc89b748f8f35ce6ddbb2e3521fb2f6901f2cd0e44bb235c`.

UID `10842`, first-install time, credential- and device-encrypted app-root owners and inodes, database and preferences file-family metadata, MCP policy, package grants and notification mode matched before and after replacement. The observer counted three mail-store files, one MCP connection and zero active MCP operations both times. All three stores and the preferences database had nonempty write-ahead logs or journals. Twelve aggregates therefore remain unknown. These cover accounts and unfinished accounts, folders, messages, parts, read/starred/answered flags, outbox, drafts, pending commands and active compose actions. Personal Mail remained closed and the operator closed all its jobs. Private receipts are `accepted-build-delivery/integrated-806e5425e25f/{build-handoff.json,cm-sign-receipt.json,cm-in-place-update.json,cm-operator-closure.json}`.

The published code shows folder loading status once and preserves queued mailbox scopes across optimized releases. Separate host suites passed eight folder-status, eight serializer and eleven controller cases. A synthetic Android Runtime fixture completed five on-device phases using optimized code. Two historical producers supplied four serialized commands. The candidate read those and two descriptive v1 controls, then a fresh process reopened all six canonical records byte-for-byte. It rejected v0, unknown or mixed fields, future versions and changed hosts. Cleanup removed the fixture. Private evidence is in `release-semantics-3e4/cm-art-806e5425e25f/f28329e0d6f6471bb0ea5f3e48a15f17/qualification.json`.

<a id="installed-checkpoint-3e4d8481"></a>

The earlier `3e4d8481` installation matched all 15 aggregates in its own before-and-after audit (`accepted-build-delivery/integrated-3e4d84810e51/cm-in-place-update.json`). Earlier settings work passed 52 distinct host cases, and the retail editor correction reproduced two stock failures and passed 14 candidate controls. Physical settings Back, IME, TalkBack and whole-app acceptance remain open. The combined folder list and storage/MCP changes remain private. The separate portable native UI source retains catalogs for 53 packaged locales, with minified Mail consumer and physical route verification still open.

The private compact reader pipeline passed corrected unit-source compilation. Its eleven-class test invocation then failed at the resumed-reader spinner check (`ReaderDelayedLoadingTest.kt:5955`) and subsequently reported `ENOSPC` and Java heap exhaustion, with no fresh JUnit XML. It has no runtime or performance qualification. Private custody tracks these separately in `adversarial-dec03/sole-builder-queue.md`.

The isolated CM floating-window reader check stopped before input because it could not establish trusted presentation. RD yielded to Vesper's active lease before installing or dispatching selectors. The reader error and Undo actions remain unrun in these attempts. The original error selector covers dialog visibility and Back dismissal only. Actual Retry interaction, completed Undo and touch-to-visible-glyph timing still need physical evidence. Private receipts are `r31-floating-functional/v3/operator/error-closure.json` and `r31-physical-1f1ae0a0/rd-functional-admission-52518.json`.

Earlier sections below retain the outcomes and installation identities recorded at each checkpoint.

## C197 reader source and verification

The isolated benchmark pair at `d839cd1e` used Native UI `eb6f30a5` and passed its one-test startup guard. The plain-text open–Back–reopen route then failed in Android’s `FrameLayout.layoutChildren` after Back. The first verified body took 1,060.628 ms from touch-up dispatch start, and 9 of 82 frames missed their deadlines. The failure ended the run before a three-open aggregate or the HTML route. [Benchmark evidence](c196-reader/README.md#successful-runner-startup-and-failed-reader-replay)

The current source at `f5e32d1b` includes dedicated attached hosts for pressed reader staging and pooled WebView resets. The reset-host source review, Kotlin syntax check and AAPT2 resource compilation passed. Runtime regression results and the physical replay remain pending. The standalone CSS suite at `9342e94f` passed all 38 cases for the HTML cleaner, including neutral paper beside empty head stylesheets. Rendered verification remains pending. [Reader and CSS checks](c196-reader/README.md#staging-reset-and-css-verification)

The preceding optimized production build at `a2747beb` compiled Native UI `4e9356c0` and produced an unsigned 8,100,222-byte APK that passed static checks. Both original output directories were restored. The artifact predates the staging, CSS and reset-host changes. Current build admission and public Robolectric dependency holds are recorded with the pending verification. [Artifact and UI pin](c196-reader/README.md#latest-published-native-ui-source) · [Pending verification](c196-reader/README.md#staging-reset-and-css-verification)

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

## C166 published shared UI and delivery candidate

Git publication is restored. Email producer `1a3e81e` pins published shared UI
`a4d89634`, including the new Mail section. The optimized unsigned 8,032,414-byte
APK and exact isolated QA pair built and passed independent static review.
The 53 selected host cases passed across the initial run and two isolated native
runtime recoveries; all failed receipts and unchanged header render comparisons
remain recorded. [C166 qualification and artifacts](c166-delivery/README.md)

CM's native upload and text-write diagnostics still fail. Read and ordinary
same-UID directory locking succeed; the installed helper's failed operation remains
unidentified. No new installation occurred. The last verified CM producer remains
`5337d0e`; actual reader rendering and open/swipe latency remain unqualified.

## C165 cloud reader and launcher candidate

Email producer `6f09862` with shared UI `31d5ecc1` fixes the demonstrated authored
newsletter root-class loss and adds the redesigned folded-envelope launcher mark.
It retains C164's compact reader, shared grain, text gutters and bounded loading.
The optimized unsigned APK is 8,032,326 bytes; delivery and matching isolated QA
packages passed cloud static qualification. Original failed host lanes and their
scoped recoveries remain recorded. [C165 qualification](c165-reader/README.md)

This is an uninstalled candidate. The last verified CM source remains `5337d0e`.
Physical rendering, open/swipe latency and OEM launcher behavior remain unqualified.
Prior CM upload denial and unavailable cloud Git authentication still block delivery
and publication; no alternate transfer or credential access was attempted.

## Installed C162 reader, settings and MCP follow-up

Email `5337d0e` with shared UI `342a6913` was published on main, installed on CM and independently read back. It defers split-reader warmup and the attachment summary, and adds revision-bound folder settings and MCP navigation. The preserving update matched the existing certificate, app identity, data containers and permission state. [Exact artifact, scoped checks and delivery evidence](c162-reader-settings-mcp/README.md)

The separate visual QA pair passed plain-reader fast-open, native dropdown Back and dark plain text at 2×. Folder-settings and attachment fixture recoveries, optimized-runtime timing and broader app qualification remain open.

## C162 reader and graphics lifecycle candidate

Email `2047e5f` with shared UI `2157cd7` packages the reader pane and native graphics lifecycle changes. Its exact optimized unsigned APK and separate QA pair passed cloud static audits. Publication and physical QA remain pending after the CM upload returned `permission_denied` and cloud Git authentication was unavailable. The published and independently read-back CM installation remains `5337d0e`. [Candidate artifacts, scoped checks and transfer status](c162-reader-graphics-candidate/README.md)

## Previous C162 optimized delivery

Email producer `fe58144` with shared UI `ddf2ae19` was published, installed on CM and independently read back. It delivers the retained reader and themed surfaces, lazy reader controls and unsigned disclosure, and the dark-paper contrast correction. The nondebuggable optimized artifact passed static checks. The update preserved identity, data containers, permissions and foreground. [Scoped checks, artifact identity and delivery evidence](c162-delivery/README.md)

The separate visual QA pair passed scoped light and dark authored contrast. Its fast-open timings measure the debuggable synthetic app. Optimized runtime and whole-app qualification remain open. The retained-reader warmup follow-up and later MCP and folder-settings changes were outside that artifact.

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

The older installed-package statements below are historical and superseded by C153; their unresolved checks remain open.

## C149 installed reader and appearance update

Email application source `134a11d` with shared UI `51de63ca` is now installed on CM, preserving its certificate, app ID, data directories and permissions. It adds real AMOLED-black backdrops, generated-plaintext gutters, advisory neighbor preparation, and asynchronous reader contact lookups with current-policy checks. The initial host run retained 15 passes and one fixture failure; the corrected follow-up passed all 67 cases. The optimized APK passed static audits, signing and the preserving install. Physical speed/rendering and provider authorization remain unqualified. [Exact source, tests, artifact and installation evidence](c149-reader/README.md)

## C148 local Archive rendering follow-up

The unchanged C147 application inputs passed one additional host rendering case, with six light-theme Bitmap captures at 320 × 480 dp and font scales 1 and 2. Independent visual review leaves selection paint unresolved: two rows appear selected after one selection. At large text, only 5 px of the Done label are visible while the save error remains; scrolling to reveal it fully was not exercised. The test pass does not qualify those pixels or physical behavior. Earlier fixture stalls and focus failures are retained. No new APK, installation or device timing result was produced. [Captures, fixture, failed attempts and limits](c148-archive-host/README.md)

## Candidate 147 and local follow-ups

Email remains version **0.1.0**, code **4**. Email main contains application source `cc82def0a3beb7c9ae41e15d1b4c74bcf6519841`, tree `a2854c58f65c90aa893b61629f56942de4bc06e2`. The exact source passed all 13 selected host cases. The optimized production APK and unminified visual pair passed their static audits, and the build lane was released. CM signing-only preparation completed. C51 remains the last verified personal installation. Development and compilation run under `/workspace`. CM retains private authorization and signing material.

The ordinary Email fast-forward and exact main readback succeeded. CM's clean delivery checkout fast-forwarded to the same source for the unchanged signing helper. CM performed no compilation or installation. An inline bundle request was rejected before a job was created. A native upload verified the 28,258-byte bundle before publication.

The local handoff verified Email `18fcfccd54991faccc0f64eed0dbcc843930fb1a`, tree `1613ce4c116854a50e48ff7da7bd3885786bcbf3`, then imported C146 `8dfcec98720438c3b82b19ce3c53cea4190642c9`, tree `c81e0e9b597a01b9035c8a75305089a7f12e2235`. C146 added instrumentation for actual Settings, Account Settings and Compose at 2× font scale, including a Compose case with the live keyboard. Physical execution remains pending. [Large-text fixture](../../app-email/src/androidTest/kotlin/app/smallthings/email/visual/PhysicalLargeTextViewsTest.kt)

### Recipient avatar and native pin

The C145 hardware run showed the recipient avatar as square. That compositor check failed, superseding the earlier queued status. The original hardware files are unavailable after deletion of the former PC workspace. The observed failure remains part of the verification history.

The local parent-draw regression found that a backgroundless ViewGroup could skip its manual clipping draw path. The `a10ad749` baseline showed child color at rounded corner pixel (3,3) during a parent draw. Test candidate `ab68c3f` passed the same case with manual clipping kept in the draw path. Its clipping source blob matches published `eeaec693da26d192d577942fd4df0da8bb497e03`, tree `279a9b70f5b0a84fd95f4a9bb908fb7b94f95ace`. The native commit adds a two-line correction to `97230768ade93320a3b2642c2264763207bf1d7d`. An ordinary push, exact readback and cold public source preparation verified the native pin. The manifest contains 1,166 inputs and has SHA-256 `3eeadc55189d3ffb393005e98129a8ba2d06d9061b30999dc2570cca546339a3`. [Source manifest](../../third_party/native-ui/source.json)

Five offline checks exercised the actual Email settings verifier, including the generator entry. The final clean pin passed. Missing and modified exporter inputs failed at the expected checks. Both the restored final pin and the earlier clean pin passed. At exact Email `cfb2b551d4738fbca4b78e5d48b7a03eee0a6005`, tree `c7853dabb0a0cf0a919ed4a908a5636ad9848572`, the focused application run passed the parent-draw and account-name validation cases with zero failures, errors or skips. The host regression covers the clipping mechanism. The C147 hardware compositor result remains open. [Settings verifier](../../gradle/native-ui.settings.gradle)

### Archive and reader follow-ups

The test-only archive baseline `121e8dfbd6dc136ee749ee4746fbbbd9fb511b8a`, tree `169facbb45d60c0b251c7b103ebc3fc345e64111`, ran three cases and failed all three at their assertions. A save failure showed the lookup-failure heading despite a successful lookup, a lookup error with null detail lacked its localized heading, and repeated Save during an in-flight operation issued two attempts instead of one. Reviewed change `6690d62ebd872d522782b49fccfd680d8d4294b2` separates lookup and save errors, retains the loaded choices after a save failure, and guards in-flight saves and dismissal. [Archive regression fixture](../../feature/mail/message/list/internal/src/test/kotlin/app/smallthings/email/feature/mail/message/list/internal/ui/dialog/NativeArchiveMotionTest.kt)

Reviewed reader change `cc82def0` captures selected-message metadata first. Optional cache-file stat and open now run on an advisory worker, and the lazy loader factory stays on the worker. Eligibility and cancellation checks bound optional preparation. This moves optional file access out of the selected-message delivery path. A comparable physical opening measurement remains pending. [Reader loader](../../legacy/ui/legacy/src/main/java/app/smallthings/email/legacy/activity/MessageLoaderHelperFactory.kt) · [Reader host fixture](../../legacy/ui/legacy/src/test/java/app/smallthings/email/legacy/activity/SelectedReaderHtmlSourceTest.kt)

The exact `cc82def0` candidate passed the three archive regression cases, one archive lookup case, seven selected-reader cases and two loader generation and draft cases. All four reports recorded zero failures, errors or skips.

### Production and signing

The optimized `app.smallthings.email.debug` production APK built from `cc82def0` is 13,516,884 bytes, SHA-256 `bf98b214441ec3183653ad6c5f53d6c74eec4895c3809cb9a5fdbdd8d2095a08`. The build and static audit exited 0. Independent review verified the 13 passes across four test reports, 762 ZIP entry CRCs and the notices audit for 160 runtime archives.

The unchanged CM helper signed the verified payload with the existing certificate. The signed APK is 13,525,188 bytes, SHA-256 `3cd878886bb6ef05c94975e005a8a06d9a86b379add17458a30a2120938c9b75`. The signing receipt records 762 preserved payload entries. Installed C51 and foreground focus remained unchanged. Installation was not attempted.

### Visual APK qualification

| Unminified C147 artifact | Bytes | SHA-256 |
| --- | ---: | --- |
| Visual target | 61,307,688 | `fddb7d4e517f9a162f84558fc227a234b195fbefb21ce57617ef998474a4540f` |
| Visual companion | 9,442,342 | `edbdced3913c1725998ed506212b4055436e4503e60150f5bb44d45e9c3ad606` |

The audit verified the packaged manifests and isolation, runner and component factory, three non-exported activities, and compiled selectors for the 2× Settings and Compose cases, live keyboard, Compose recipient recovery and reader capture. No device execution occurred. The pair's QA certificate SHA-256 `9bd8f43327109b713e2baea9498d1de817dd03f42f7753b3fb0bec8e9fc9fa19` differs from the deployed C145 QA certificate `8f5ae8…`, so this pair cannot replace the existing QA installation in place.

| Retained local evidence | SHA-256 |
| --- | --- |
| Parent-draw baseline and candidate qualification seal | `7920bddcd448ce5328e3115951d98e6ec95d7008d41d1bbedc4b0e98ff4f642b` |
| Native publication and cold public preparation receipt | `300f6f37a95e6b148f304c38e4c2e4dce79a08ea62fa05791b4645a154b716a1` |
| Five offline pin-verifier cases | `8f8a7f03b580e6626414938cb9928b06e48ac2e620ee2ff9da29a795a6a301e6` |
| `cfb2b551` focused host qualification seal | `871d3ab185fbbb728e875c8ddf4330b88085bb69d58e63bc0f2e1bd3bc54ed43` |
| Test-only archive baseline seal | `b93b54aa037fda734e3c96e46c6194e1125bccba4eba06edbc4153b1b533981a` |
| `cc82def0` archive and reader qualification seal | `046d9aad86f816ef2cc5c5054dd20c344b7fb53c39813e83ec1eec4d5fd69e56` |
| Email main publication and CM delivery-source handoff | `276aa173e0987150a399859d75fdfee1ccdc6ed59e42354c4a5331efb86a889f` |
| Optimized production APK qualification seal | `9c5e0e17b449347dc93ebae4bb432bf8dcb99879afbaae33e217b4c2bc1dc916` |
| Sanitized CM signing-only receipt | `960572788981a3af8826eab5e15609bd9c45043f81983122130e222bf91eb761` |
| Unminified visual pair qualification seal | `31cd525843b03acef98f7eb2ee5d9eaf5682cb13fc81556c7df2acf3322d4da9` |
| Combined exact artifact seal | `04ab6eee6df0f86c5a45c7e4309326e5b8a5c88b231705988231124e6a997fde` |

### Outstanding verification

Physical qualification and personal installation remain open. The physical custody question is unanswered, and the stopped DC/RD connection cannot be used to check the queue. The avatar compositor regression, 2× large-text and live-keyboard cases, spoken accessibility and comparable ordinary openings still need a currently authorized physical path. There is no new physical timing or full-screen result.

The donor release and Email debug Google client IDs and callbacks differ. Existing grant binding and validity remain unknown. Any needed fresh grant requires private destination sign-in and provider consent. No provider grant was copied and no real mail was sent. The source, host and artifact reviews cover the cases and audits listed here.

## Candidate 145 verification

Email main contains the published C145 application source,
`d9b9e7a8463cf2e0e7b6cb32e3b4e7e61d6b7ebe`, tree
`78215fc5b877380e573362ab55adbbf2f0656891`. This revision produced the
C145 APKs. The ordinary fast-forward from C144's docs-only
`b648001afd393445afcd376c74e30ac4ad62a7e5` and exact remote readback
both exited 0. The publication claim released. Publication receipt
SHA-256
`f19d3ef92274fc2d6ca9f219bfe6ee8f7925c4244cbf4ed6d3f062e7922f502c`.

The shared UI pin is `a10ad7493871642d1495bc607459483b38247f31`.
The manifest has 1,149 inputs and SHA-256
`e38c105e9b0c9d4ddedf5816ca383d5fc50ae4d0cdc501c15d269edd6711cd2d`.
[Source manifest](../../third_party/native-ui/source.json)

### Host tests and generated resources

An initial Gradle invocation failed before test execution because
`:build-plugin` could not resolve `:native-ui`. The corrected exact
source run passed four cases with zero failures, errors or skips. Its
independent readback exited 0 (DC 84558). The cases cover adaptive Theme
dropdown selection and retirement, toolbar press ownership, exporter
recipe agreement with the default control palette, and preservation of
custom and Light foreground resolution.
[Settings test](../../legacy/ui/legacy/src/test/java/app/smallthings/email/legacy/ui/settings/general/NativeSettingsPreferencesTest.kt) ·
[Toolbar test](../../legacy/ui/legacy/src/test/java/app/smallthings/email/legacy/ui/toolbar/NativeMailToolbarTest.kt)

| Retained JUnit report | SHA-256 |
| --- | --- |
| Settings dropdown | `d7d10ab64761553b74a3edce2ab695fe6f174573890fe48698ced6fe32067efa` |
| Toolbar owner | `174d3fd8de52ff650543a67bbb69c64f8b5524065c3db148da96b5864a3924a5` |
| Foreground recipe | `85adb2238efb159f8c222fda5ae96a0792df89a8ed82ad5f25409ba525964b9a` |

The foreground generator audit verified its bitmap and both XML
outputs. All 1,048,576 RGBA pixels matched the 1,024 × 1,024 reference.
The resource contains fill `#FF0E0E0E`, repeat tiling and grain alpha
0.5. Generator audit receipt SHA-256
`07912d6ccf695e6294734d953f22b948b12a432c943d108ed2574adf01aef774`.
The evidence covers the recipe and emitted resources.

### APK audits and signing preparation

| C145 artifact | Bytes | SHA-256 |
| --- | ---: | --- |
| Optimized visual target | 13,356,390 | `cfd40dc04caa64c6a5414e1e28df12ea113d160e1a9e12107ffd3fde6e11dabd` |
| Visual companion | 8,813,954 | `b52613d862a7ea144e1ae47aa18ed0794295fcf6ac61d341154a5247dad13ae0` |
| Optimized unsigned production | 13,516,172 | `ad73d886ae9837b8e39313be1809b8f328b9187869b3a795ee7865e586379a60` |
| CM signed production | 13,525,188 | `95e0cf8f60ab4a39ed904a84ed1853091ec83f65dbfa0a9fd3cbf1235b34f436` |

The visual pair passed the package, resource and static DEX audits.
The linkage check resolved 8,951 cross-APK member sites and checked 1,950
target type sites, with zero unresolved cross-APK members. The two optional
SDK sites and five public-SDK-hidden AndroidX edges retain their prior
limits. Visual audit seal SHA-256
`7ed7becbf40f82b36507992d73cd781455d7fb3255db44941b33028f2cf84f23`.

Unsigned production session `281474976721472` and independent audit
session `281474976721485` exited 0 (DC 84795 and 84821). The compact
artifact preserved all 762 payload entries. The legal comparison matched
160 runtime archives and 29 packaged notices. The audit found no compiler
or exporter classes among 19,928 DEX class definitions. Shipping audit
seal SHA-256
`782b842653e1a14e5d6839d8e57cc03dbdf9516355f4a15279a7bd130ea70703`.

The unchanged CM helper preserved all 762 entries and used the existing
certificate with v2/v3 signatures. Payload SHA-256
`1085e4cac52c492720368ed92197604ba93b290dda9d0d06ff734d94b8308853`.
Signing-only receipt SHA-256
`b3978daa044474a39b6c4e8f69bde8f9007df83ba0bca8cc2d3389cff5bed6e1`.
Notice 32905 closed signing coordination. C51 and foreground focus remained
unchanged. No personal installation was attempted.

### Physical qualification and provider boundary

One replacement request with the revised, reviewed operator is queued
behind active ownership. Its C145 binding SHA-256 is
`a597007c02d5d52ab15e90a530b14fac53d81ff914f77585d8faa96369aed0c8`.
The operator checks exact owned QA package state across the affirmative
user roster and user-0 peer package inventory. The earlier C137
user-22 peer-inventory denial remains in the historical record. Fresh
operational admission and C145 device outcomes are pending. There are
no C145 compositor captures, full-screen 2× or spoken accessibility
results, or ordinary timing measurements. The previous 0/0/0.5
animation-scale observation falls outside an ordinary 1× cohort,
which needs a read-only observation of 1/1/1. Final whole-task review
votes remain unavailable.

A static, method-bound comparison of the exact installed donor APK and
the C144 Email debug APK verified the same issuer, `accounts.google.com`,
with different public client IDs and redirect URIs. The donor release
uses `net.thunderbird.android:/oauth2redirect` and Email debug uses
`net.thunderbird.android.debug:/oauth2redirect`. The relevant Email
configuration source is unchanged in C145. Public proof SHA-256
`56de14e69aa4b2aab7425733fa8cc641822a1ba9824642dd343c0dfbbad2a395`.
A storage-format conversion cannot change the client binding of an
existing OAuth grant. Stored grant binding and validity, and provider
acceptance, remain unverified. Any needed fresh grant requires private
destination sign-in and provider consent. No credential transfer,
registration change or real mail send occurred.

## Candidate 144 source publication

Email main contains the published C144 application source,
`9dcf4eb48ea01a32e05bc200620e32f9aa6c6b76`, tree
`695b4225d2878b5110965cdaaa62749b8b0f122c`. That revision produces the
C144 artifacts described below. It updates the shared
pin from C143 to `ce14e6dfd6f27579a84b9fd5153f1d5e6bdda7ab`, tree
`b4639e6cb7d2c12c112f7ff59770b1e2b22ad70e`. Parent
`202700702f1be2b052c60043bac41ae8a8735056` retains the C143 shared
contribution. Parent `360d776287d688bea19355309c4f62f1c1f3d9fd`
is the upstream main discovered before the earlier push (notice 32517).
The pin records 1,145 tracked inputs and SHA-256
`9bd60c4db0b3f58f7dddfda138f7f1eb36633f5755e97ac236447ecb15d21389`.
[Source manifest](../../third_party/native-ui/source.json)

Ordinary non-forced fast-forwards advanced shared main from
`360d776` to `ce14e6d`, then Email main from C136 to `9dcf4eb`.
Both pushes and both exact remote main readbacks exited 0. The publication
claim released, and notice 32620 recorded the result. The sanitized
publication receipt SHA-256 is
`5ca4d348d8c0ddfe339efd3d44249d3ca462d13f8b29516773829616d7cbd2f2`.

Two directed C144 host cases passed with zero failures, errors or skips.
They cover accepted choice and retirement in the adaptive Theme dropdown,
and preservation of an admitted toolbar press's owner. Original session
`281474976721276` exited 0 (DC 81973). Independent readback DC 82013
confirmed clean source bookends. The Settings dropdown XML SHA-256 is
`27f4f207f789ac2aad1b95c5ac977cc6c85aca12b36edb5f9bda20a40c6448e3`.
The toolbar owner XML SHA-256 is
`67d5c06485b8f50f404f311fb326f1abebd1fa98cca9d53f1c1069f6dd54c7c5`.

Independent source review found a zero-body space issue in the shared
opt-in pinned-footer path. C144 Email has no tracked call to
`setContentWithPinnedActions`. The inspected Email dialogs use ordinary
scrollable content and the dropdown uses an attached overlay. The shared
issue remains outside the Email batch. Full-screen responsive rendering
remains unqualified.

### C144 artifact qualification

The C144 optimized visual pair passed host package, resources and static
linkage checks. It retained 8,951 resolved cross-APK member sites and
1,950 target type sites, with two optional SDK sites and five public-SDK
hidden AndroidX edges carrying their prior limitations. The companion is
byte-identical to C143's. The C144 qualification seal has SHA-256
`f6d0201708fe3de20d2da610b5a7cf1e995bd53aa2012123e3739dae5ce47e21`.

| C144 APK | Bytes | SHA-256 |
| --- | ---: | --- |
| Optimized visual target | 13,356,238 | `8c215e5d0be117397164c62efffcad6cf028a581ac87c670e13ee0dfd396992c` |
| Visual companion | 7,720,737 | `4e24a28e9076ca3962f70bc193cad5d242903d6b818416eb8513398a23ca322b` |
| Optimized unsigned production | 13,516,024 | `b459717571069089f0c3ec1f078838da06c4c1ea2836ee3dcf08bfdd513d5764` |

The production graph, original session `281474976721307`, exited 0
in 2m 36s (DC 82424). Host qualification passed (DC 82464), including
16 KiB alignment and equality of all 762 payload entries with the
compact-build input. Compared with C143, the unsigned production
payload changed only three DEX entries. Runtime inventory comparison
matched all 160 archives and 29 packaged notice entries. The shipping
audit seal has SHA-256
`d62a9c9ae783cc4f26500003917949bca9593e49be38c8c5f3d90c218ca021f8`.
The build jobs closed and their claim was released.

### C144 signing preparation and remaining qualification

CM signing-only preparation completed with exit 0 and drained output.
Initial stage creation returned `INVALID_ARGUMENT` before issuing a
job. Read-only reconciliation found no C144 stage. A fresh request
then succeeded. The selected-file helper verified the unsigned APK in
52 blocks, and the native upload matched its size and hash.

The unchanged helper produced a 13,525,188-byte C144 APK with v2/v3
signatures under the existing certificate. Signed SHA-256
`ae7381ca9cba57ac8bb22ee713866bc98b37feb3110808e704135f0e1c512e7b`.
The helper preserved all 762 entries and verified payload SHA-256
`88877db0cef4d1c4980ce1effe5167ad5fe3c0ff49d67aea774ddd1228faddee`.
Existing certificate SHA-256
`2bf6936539754cf9c4454feaae31c6d89907cfb53fb2541dc74f837176f92987`.
Unchanged helper SHA-256
`32b1606ae254648341bdfa9e2e4617f58670b87517b98273c004bfb8a951cbe1`.
Original signing receipt SHA-256
`1dc40e4e8d772a1048da48c1160c3fa2b449e47a7f81f3469e9892e1848e0758`
and sanitized record SHA-256
`d7f4e9e4de35a0d37b0a320d6f0461b70e334579d891bf9cd595a9865621b153`
retain producer `9dcf4eb`. Notice 32686 closed signing coordination.
There was no install or physical dispatch. C51's UID, grants, data
identities and foreground state remained unchanged. The earlier signed
APK retains C143 `47048f0` as its producer.

The unchanged successor adapter `438b34c` requires the older `d641d22`
pin and rejects C144 before a device claim. The C144 host-only binding
verified the exact APKs and 1,145 pin inputs. Its SHA-256 is
`0896255abcef3d86d55fb16837c7bb74bb5689f0d50e383c390bab54ab8bd939`.
The proposed pin adapter patch, SHA-256
`742291af0d865bdb987aaad001badc4b2b50b7d026ad6318ccb08c5005ba169c`,
is unapplied. The hypothetical adapter SHA-256
`430e9087203a881f9e82d4edcd15ad5577713bdc569f166abfeca960533dd6a2`
carries host-only evidence. User 22 inventory access and successor admission
remain unresolved. The observed animation scales were 0/0/0.5. An ordinary
opening comparison needs read-only observation of 1/1/1, and no C144
opening-time result is recorded. Existing authorization and the donor's
effective provider registration, client and redirect compatibility remain
unverified. A fresh grant requires private destination sign-in and
provider consent if needed. No credentials were copied or real mail sent.

## Candidate 143 local verification

C143 is the prior local qualification and signing checkpoint
`47048f02f656a0c6d3a0e4621f6919415a2fe90a`, tree
`8a25109bdc26b43ff5c707ddc78d1d9c9cc550dd`. At this checkpoint,
published Email main read back as C136
`83c57ab4f46524ebbb99f18c2bb0acfaefb30746` and C51 remained installed.

The local SmallThingz merge `202700702f1be2b052c60043bac41ae8a8735056`,
tree `95aa1af6d3aa0327f767ab5fd472b8208f7029b9`, joins the C137 library
candidate `d641d2264352ac11ac519d005e0d19c7e423ff6b` and published shared
main `db6c8be6115541010d6d682c2307d0df157fbf4d` (upstream notice 32171).
Independent source review matched all 1,142 tracked input blobs to the
pin. Manifest SHA-256
`dfe06f8580fe0156076085704d71aa89a4775611df232e2a3f07fb560e9f75f7`.
The C143 authenticated CM remote readback completed with exit 0 and
drained output. Email main was still C136 and shared main was
`db6c8be6115541010d6d682c2307d0df157fbf4d`. The shared owner received the
qualified integration handoff in notice 32402. Both commits were local
at this checkpoint and later became ancestors of the C144 main tips.

### Focused host outcomes

| Evidence | Observed result | Original receipt |
| --- | --- | --- |
| C138 `499fcbb` → C139 `90cb397` | The Compose clickable node failed its AVAILABLE name assertion with null. The repaired node passed the case covering its name, six visible states, hidden transitions and click delegation. | DC 76680/1 and 76838/0 |
| C140 `e0f45a1` → C141 `a4fb073` | Settings and Account Settings each passed geometry and failed the measurement count. They measured at full and remaining height. C141 passed all three cases, including the unchanged wrap-content control, and measured each screen body once at its remaining height. | DC 77187/1 and 77376/0 |
| C142 `ae55b53` and C143 `47048f0` | C142 passed all three strengthened Settings cases. C143 passed those three and Compose, with zero failures, errors or skips. Both recorded eight heading witnesses. Resources and measured paragraphs reported scale 1 at 560 dp and scale 2 at 224 dp. In both LTR and RTL, Account Settings resolved from 12 to 24 px and Settings from 22 to 35 px. | DC 77817/0 and 78202/0, C143 session `281474976721047` |
| NativeChip `88c62fe` → `20270070` | Both positive glyph controls passed. The API 28 JVM baseline observed four total inflations against two expected. The merged candidate passed with zero extra group inflations and preserved style, child identity and checked state. | DC 78595/1 and 78717/0 |
| C143 upstream consumers | Two directed host cases passed. The adaptive Theme dropdown commits only accepted selections and retires on resize or detach. A fresh toolbar tap uses the replacement owner, and an admitted press stays with its original owner. | DC 79096/0, session `281474976721134` |

| Retained test record | SHA-256 |
| --- | --- |
| C138 Compose XML | `31608f3aaa21ce4a2e398938c5b394d7a7d9f25d9e5aa0477d30828b55ad4e82` |
| C139 Compose XML | `344287280704ea5e117404fe5f1e47cc1bd78f96386323787740d435d829c118` |
| C140 Settings XML | `882a727e330f358a8405fc887e4c67df903d302b2ca9e97ffa4a1b3bc6c2d527` |
| C141 Settings XML | `07851952cabf0120ec1c225a4ce16a22f1e5fa19642456c3db6632af4e3880b2` |
| C142 Settings XML | `15a6c82555f0324b505ccfec4df9c2373b0a7e77aa3da4f86c46a90fca9cfbac` |
| C143 Settings XML | `a71bd169459ff51c01ec2a3d0ded9d6bc057fa3317c6550d76a17f213f20aede` |
| C143 Compose XML | `41ac323e354b8a52c8e6bcf9138784964377d055fe0a8781da7fbbe5bc8b60d3` |
| NativeChip baseline XML | `c4bb73c1f50782fd5a055b66429afe04b12d554383916df5f61437a16994f98b` |
| NativeChip merged XML | `478c6a34f5f39a95665eba520b223d6acac09f13268f4642d1a3c73c1cdb0443` |
| C143 Settings dropdown XML | `68eabf22d533d49f2d55d1cb206c6a3040ca9bb8fccea216943c8e17739a470e` |
| C143 toolbar owner XML | `e3d6fbcc591a2fd67a58184425417a491ab6b0fcaaf8080d45097b0e403639ed` |

The host cases cover the tested nodes, headings, measures and constructor
path. Full-screen Settings and Compose at 2×, recipient avatar compositor
rendering, TalkBack speech and focus, and ordinary opening time still need
device evidence.

### Carried physical checkpoints and current admission

C135 ran all nine cases. Its three performance cases, three appearance
cases and neutral Light/Dark case passed. Both reader cases captured
attachment-only and then failed the mixed-state full-row assertion before
another capture. The fixture had not requested scrolling, and neither
reached the reopened state. Review also found a square recipient
monogram. The C136 companion requested the full attachment rectangle from
the responsible scroll owner and passed both themes on the byte-identical
C135 target, including mixed and reopened states with the original
strict geometry. C136 signing reproduced the C135 signed bytes.

C136's separate ART diagnostic sampled 111.404 ms and 115.161 ms direct
Settings and account first-layout bands and observed a discarded checkbox
glyph inflation stack. It supplies no time attribution or speedup.

C137's visual pair passed host package and linkage audit. C137 also
produced a host-qualified unsigned 13,514,828-byte production APK whose
762 payload entries matched. SHA-256
`0187957923b3521933de8563bbde3366ecbd0fd9362c88ed5e00b217316e57f0`.
Those artifacts retain C137 as their producer.

C143's optimized visual build completed in original session
`281474976721119` (DC 78995/0). The exact staged pair passed host package,
packaged Settings and Compose resource checks, and static DEX linkage.
The audit resolved 8,951 cross-APK member sites and checked 1,950 target
type sites. Two optional SDK sites and five public-SDK-hidden AndroidX
edges retain their previous limits. The C143 and C137 APK entry-name
sets and normalized R8 rules match. Static qualification does not
exercise Android rendering or route reachability.

| C143 visual APK | Bytes | SHA-256 |
| --- | ---: | --- |
| Target | 13,356,238 | `00d0a78ebb36d335dda1a780f6be36f7ccc566a1db0dab2e8f700922f5faf5b2` |
| Companion | 7,720,737 | `4e24a28e9076ca3962f70bc193cad5d242903d6b818416eb8513398a23ca322b` |

The qualification seal has SHA-256
`4624cbd541bf9a877d69a9fa7e9d10caef53e049368c1e10a98624f99a3fbbcc`
(DC 79025 and 79053).

The exact C143 optimized unsigned production APK passed host
qualification in original session `281474976721146` (DC 79262/0,
79295/0 and 79306/0). It is 13,516,024 bytes, SHA-256
`b447a24d4956779a0f748bf7f62035dea2b7878529066bf1edf94972d95b2c54`.
All 762 payload entries matched, 16 KiB alignment passed and the
artifact carries no signature. The C143 and C137 runtime inventories
are byte-identical, with matched bytes for 160 runtime archives and
29 packaged notice entries. Shipping audit seal SHA-256
`6608dc2307b33f1d07f3b471af0145e60441c827741b8f2c87aa849b505ffac1`.

CM signing-only preparation completed with exit 0 and drained output.
A native export returned a URI the HTTPS-only local downloader could
not use, and its assertion stopped before network or file I/O. The
existing selected-file helper transferred the exact unsigned APK in
52 blocks. Native upload succeeded and an independent CM hash matched.
The unchanged signing helper produced a 13,525,188-byte APK with v2/v3
signatures and preserved all 762 payload entries. Signed SHA-256
`c2b3827088c8e80afdfa18c0aab851ab743e40a8b3211934332162c55a07447d`.
Existing certificate SHA-256
`2bf6936539754cf9c4454feaae31c6d89907cfb53fb2541dc74f837176f92987`.
Sanitized signing and transfer receipt SHA-256
`06a0202397eecf52b21cd2e6f7ecafd997c11f3cb512a1bade62544c4e12eb37`
(DC 79665). C51, its grants and data identities, and foreground focus
remained unchanged. Installation was not attempted.

The C137 NativeUI regression baseline first-install session
`281474976720869` refused before action with unresolved package
inventory. C143 had no physical dispatch. Read-only diagnostic
session `281474976720964` found that both exact and full user-22 package
queries exited 0 with empty stdout and reported a permission denial and
error on stderr. Both turns released, zero mutations were recorded,
and outstanding device requests were withdrawn in notice 32210. Device
guard, settings, profile and permissions were left intact. Window,
transition and animator scales were 0/0/0.5 before and after. An ordinary
comparison requires read-only observation of 1/1/1. Temporary global
animation-scale writes are outside this scope.

The unchanged successor adapter, SHA-256
`438b34cad80c8056305c5f196e85b9838a0287a0a92c27ecb526099cc7fe0b35`,
requires the earlier `d641d22` pin and would reject the exact C143
`20270070` pin before claiming the device. The C143 host-only binding
verified the APKs and all 1,142 pinned inputs. Binding SHA-256
`4ded26c343884d1ecb87e8755a64f46c6461266d25cf1f22276f572b673cd10f`.
Runtime admission remains a separate dependency from user 22 inventory
access.

### Remaining qualification

Physical execution requires package inventory access and a compatible
admission path in an authorized QA environment. A personal app update
still depends on physical qualification, fresh admission and a
preserving install.

The prior public donor code projection establishes its mobile preset
default for new Google requests when both stored keys are absent. Original
registration-read receipts and run continuation returned `Unknown request`
and `Unknown run`. The job was left unreplayed, and no credentials were
copied. The exact public donor APK was unavailable in the checked offline
artifact roots. Donor registration equivalence and existing session
validity remain open. Any fresh authorization depends on private
destination sign-in and provider consent.

The six original functional reviewers are unavailable. Their preliminary
findings and the later bounded reviews retain their original scope.
There are no final whole-task votes on this checkpoint.

## Candidate 51 stabilization

This verification covered local draft persistence, send admission,
selection, drawer counts, avatar editing, theme changes and Special Folders.
The source evidence includes all 2,779 scoped implementation and support files.
[Stabilization report](stabilization-2026-11-25.md)

Candidate 51 was installed on CM with its original signer and existing
data directories retained. Its source was published to `main`. The report
and evidence additions for that checkpoint changed documentation only.

The following delivery and performance records retain their original candidate attribution.

## Delivery record

Shipping source `1b1f5a02b1b26b23613aca7b0d01e8ea6339960a`, tree
`bda9cadfb7cbfb34695ff0f4783343834c7fe30c`. The unsigned APK is 13,408,032
bytes and passed the package audits. SHA-256
`cf1e4795abd126af59404465abe3c26b9fd5a6484fff4bf797c42f5f2bc2d4ba`.
The pinned SmallThingz Kotlin UI revision `0f563378e3c6967936ace0f0b1aedb0675e4b83c`
was published to library main.

The signed APK installed in place and matched the read-back artifact.
Package `app.smallthings.email.debug`, version **0.1.0/code 4**, signed APK
**13,414,504 bytes**, SHA-256
`02f35944912bf3028271850442f3553005f5008721afbbd71394855ff20df4e6`.
The signing certificate, existing UID, first-install record and credential-
and device-encrypted data directory identities were preserved. Primary
foreground focus was unchanged. The personal app was not launched, and
the check did not read personal content.

| Record | SHA-256 |
| --- | --- |
| Signing | `7bbcb001fb7a589ef59e62444884faf732926dbaf854515cb1c53c7a898c1dc1` |
| In-place installation | `e1f82e65b68e1ecb1285e217ad09d2c0036ec542669cf38123f17ef2ab093db7` |

Candidate 36 adds documentation to Candidate 35. The six ordinary device
flows and four matched optimized performance pairs used isolated C35 APKs.
Those APKs use a separate package from the signed personal build.

Email published the shipping commit to main by fast-forward on
25 November 2026 at 02:51 UTC. Main was the only remote branch at verification.
Five annotated tags preserve the theme baseline and optimized measurement
producers.

| Tag | Preserved source |
| --- | --- |
| `archive/2026-11-25/email-performance-theme-baseline` | `fd9f6d517f96821bfb17027517535540e278199d` |
| `verification/2026-11-25/optimized-baseline` | `944980bf561930bf34c8e5bf8340b120bd4f48cd` |
| `verification/2026-11-25/optimized-c31` | `bdefc00b8fd8ed50af2e64e0d4fa4ed432e5efd4` |
| `verification/2026-11-25/optimized-c32` | `e960dc8a34b5044a937d593d6127a2ab188bdd7c` |
| `verification/2026-11-25/optimized-c35` | `b0744cc245ecbd0c48c29582277091de7de7ff0c` |

## Behavior coverage

| Area | Change and evidence |
| --- | --- |
| Accounts and import | Account removal revokes MCP permissions while retaining durable operation receipts. Transport edits fence stale OAuth state, and existing accounts reject incoming mailbox changes before probe or save. Import publishes accounts after provisioning and reconciles pending preference writes by key. Imported language updates while the app is running. C26 covered account manager, mailbox gate, updater and importer contracts. The language tests reran in C31. |
| Drafts, recipients and delivery | Compose waits for durable draft saves and Outbox admission, retains newer draft revisions, and blocks incomplete replies from sending with only the default Bcc. Delivery records accepted SMTP sends before filing and supports filing recovery. Confirmed folder emptying keeps its original mailbox scope. C26 exercised local storage transactions and scripted protocol paths. C31 reran composer, recipient and draft-loader cases. |
| Push and diagnostics | Account removal retires push workers and releases their locks. Protocol diagnostics suppress credentials and mailbox details. OpenPGP cancellation releases ownership, and encrypted draft saves require a key. The recorded runs cover local and scripted paths. |
| Settings and UI | The source inventory classified 199 settings definitions, including routes, presentation rows and gated controls. The physical runs cover the named routes, widths and revisions in the checks below. |

The source review and test runs cover selected implementation paths. Live
providers, real mail transport, warm remote WebView cache exclusion and
normal-speed visual transitions remain unverified. The historical optimized
recipient serialization replay requires its original producer and verifier.

## Current checkpoints

| Checkpoint | App source | SmallThingz Kotlin UI pin |
| --- | --- | --- |
| Candidate 35 | `3462f30a15930111d1cd3ad796728dd8559811e2`, tree `43563518f0df4fd7f091f896b5395a8f2f451e31` | `0f563378e3c6967936ace0f0b1aedb0675e4b83c` |
| Candidate 34 | `e2fa5f4d6bf0469d8696adc1ba3efdd97037c1bf` | `5368011a93160da66565149ed618ceb9b2995403` |
| Candidate 32 | `0e206e589b431f09ff0d47ee139cb00be5f6917c`, tree `0f682feee94ff53b3d48e53e7cebe8c0aefced31` | `5368011a93160da66565149ed618ceb9b2995403` |
| Candidate 31 | `aa6cfab84e552c1ae0a6c12aff2f785cd74221c9`, tree `af531628dd9daaa96201d0c129e9d4fc2dc6f528` | `5368011a93160da66565149ed618ceb9b2995403` |
| Candidate 29 | `12cbc6655f9e41c90ff707cbcfc70df079c76051`, tree `dfad56f1b1b24c3b1486b05141ddfa7f1bdb59d7` | `51172034e1d8a3b9004b1be3576d2df706a4ef8e` |
| Candidate 28 | `1ca8baa663fb1c8052895fd9d20252a2c494f493` | `51172034e1d8a3b9004b1be3576d2df706a4ef8e` |
| Candidate 26 | `7d5fbf830647e02adedf1a4f444c0414f4f5a0fc`, tree `e0735269127b718478ea2985fbff0442bca49d43` | `51172034e1d8a3b9004b1be3576d2df706a4ef8e` |
| Candidate 25 | `3941730ce428b93c586038b79448180e32047c0d`, tree `767f722929ed52db34e79a8a3efb458ff8f93517` | `fc4c94c15fb74835c3f8632a99ca45f5e68b43f0` |

The Candidate 35 library pin merges the previous `5368011a` revision with
upstream `dd0f2130bfa918589d7242c7abf5904dd9271a3a`. The manifest records
1,011 files, whose digests were checked against the pinned source.
Manifest SHA-256
`5709e19b67dcbd5c41d6f981730f574bc04b0fce0478101f8235b31dd23056a0`.
[Source manifest](../../third_party/native-ui/source.json)

| Evidence | Scope and outcome |
| --- | --- |
| Source review | The settings inventory records 199 definitions, including routes, gated options and presentation rows. The current reconciliation traced 34 previously flagged definitions. The reviewed paths include live preference application, serialized preference writes, account and folder scope, and retired or gated options. |
| Candidate 23 physical QA | Seven of nine attempts passed with app `e5a8a38aceaf938666647c4b2e8544c6152fbbc3` and the same library pin. Passed checks included avatar persistence, narrow Manage Folders, sort order, folder position, hiding the compose timezone, and recipient-field visibility. Special Folders timed out before selection. The reader reached the subsequent synthetic image cache control, which failed. |
| Candidate 23 host | 593 cases in the retained JUnit XML passed. The host command exited with an error, and the legacy core and legacy UI test tasks did not run. |
| SmallThingz library host | 78 cases across 11 classes passed for the library artifact built from `fc4c94c15fb74835c3f8632a99ca45f5e68b43f0`. Its Android instrumentation companion came from `6a8943df3c10314abbbb9812a1c0bb8e305826a1`. |
| Home reference captures | The reference app from `1584e32ddc3e17f9f0ad5c435e11f3f1aa6a1a42` and test producer `860a7724636e8029dc7663eca0ca25868acb9f65` captured the Home overview, drawer, account switcher, selected account, selected folder and sort options at 224 and 360 dp. Sort was paired with Candidate 5 screenshots from `275821ea9e282b0018affaa71c125339143220f9`. |
| Client Identity host Save and reopen | The three app-common suites passed all 49 cases on the isolated Candidate 26 follow-up `29e34db90de9e2372799906a533ba8f14be48fe6`. The new case saves a synthetic custom profile through the account store and reloads it from a fresh storage provider, preserving the incoming endpoint, namespace and outgoing settings. The validation use case uses a fake IMAP transport. |
| Earlier Candidate 19 physical QA | Three of eight initial attempts passed with app `2dee180fcee8e557fe168b067b5e3b5e9c3783a2`. The other attempts stopped on two Outbox capture guards, two manual-unread checks, and one reader inline-image check. These outcomes apply to the earlier build. |
| Candidate 26 host | 906 passed and two skipped across 61 JUnit reports. Of the passes, 528 came from executed tasks and 378 from tasks Gradle reported up to date. The priority invocation exited with a missing test classpath dependency in app-common. Its three omitted suites passed on the one-line test-only follow-up `29e34db90de9e2372799906a533ba8f14be48fe6`, which also produced the nonpriority report. |
| Candidate 28 priority host | 150 passed and three failed. The composer fixture failures cover failed-forward recovery, delayed Reply All across rotation, and saving an ordinary draft with a correctable address. These failures remain in the Candidate 28 record. |
| Candidate 26 theme observation | The account-name sheet rendered light under the explicit Light choice. The reader and sort menu raster appeared dark while the app reported a light palette. Later source opts the app's Light theme out of Android Force Dark. Enhanced accessibility inversion remained enabled. |
| Candidate 25 host | The priority host run recorded 265 passes, 33 failures and two skips. App language publication, pending preference import, privacy initialization, drawer preference updates and push controller account removal checks passed. The failure set includes importer fixture initialization, POP import retry, IMAP push lifecycle, composer and toolbar checks. The Candidate 26 records above used the repaired fixtures. |
| Candidate 29 physical QA | Two of four runs passed. The 360 dp composer showed the recovery sheet with readable labels and actions. The 224 dp run failed its paragraph geometry check. The long-dropdown run flung past its expected next item. The theme run supplied Light and Dark captures; under the device's existing enhanced inversion, the Light reader and sort raster remained dark. |
| Candidate 33 priority host | The HTML suite executed 51 passes. The nullable account ID compiler error stopped the legacy tests that exercise reader preparation and the avatar editor. |
| Candidate 34 priority host | 75 passes across eight JUnit classes. Gradle executed 24 cases and reported 51 unchanged C33 HTML cases up to date. The rerun includes the missing-owner lease regression, reader loader and lifecycle checks, and avatar picker session behavior. Summary SHA-256 `8e6cdbfef539eb7314fe81aec3667dbe1c8525b0c93daa3b570348ddf50c8a40`. |
| Candidate 35 app host | All 27 targeted cases across two classes passed. Summary SHA-256 `c8f44826766842bf10c35ff3900191b3b79e736ebd8e38c0b11456b53f5e74ab`. |
| Candidate 35 physical QA | All six ordinary private-device flows passed. Opening an Inbox message marked the selected message read while its unread neighbor stayed unread. Manual unread, star counts and account switching passed. The reader reused its renderer over six bindings across two accounts and checked local inline attachment bytes and pixels. The theme flow applied Light and Dark and restored System. At 224 dp the avatar editor reopened saved icon, color and synthetic photo choices. The fixture supplies a private PNG through an intercepted picker result and checks the stored bytes. Cancel preserved the saved color and icon. |
| Candidate 35 ordinary timing | Subject appeared after 288, 148 and 139 ms. Body appeared after 654, 222 and 240 ms. These samples come from the ordinary visual fixture. |
| Candidate 35 library host | All 118 cases across 18 classes passed. Summary SHA-256 `7a67c052f657a0b570c680cb7679b902202a7a9db435a098200480a143caaf49`. Shared library policy tests cover raised modal colors in AMOLED mode. Email uses the default surface preset and exposes System, Light and Dark. |
| Candidate 32 priority host | 72 cases passed across five classes, with no failures or skips. The rerun covers HTML head prefix, sanitization and reader cache checks, along with native settings selector tests. The retained summary SHA-256 is `a200a8b347adf8ba67b9f43df17be66a1ce2e393d44c184344b84bb71f8ed0d7`. |
| Candidate 32 physical QA | Three 360 dp flows passed on visual APK `49f619b274b8e31809c8af779a64c749f09004083093578cfbca459f6660f5a6` with the Candidate 31 companion. Home and reader timing, theme changes, and reader cache isolation ran on the private display. The cache test checked six bindings, same-UID separation across two synthetic accounts, changed content, fresh document tokens and local inline attachment bytes and pixels. All runs retained primary focus and device settings. |
| Candidate 31 priority host | 105 cases passed across 12 executed UI test classes, with no failures or skips. The rerun covers compose state and recovery, recipient ownership, draft loading, attachment refresh, reader gestures and Spam confirmation, threading, toolbar commands, app language and settings search. |
| Candidate 31 physical QA | Four runs passed on the private visual APK `16aeb7dce514f9c5c2de15fabe85d4eddcbeffcfec2ef324604d5c085e35a837` and companion `79c747cc7bbceb0d1a5433fd5402e27e3efc427c1d1f1d23c12587b72ff1e561`. The 224 dp composer recovery check and the 360 dp controlled dropdown drag, Home and reader timing, and Light/Dark theme checks passed. Primary focus and phone settings were preserved. The theme run confirmed matching Light metadata in the menu and account-name dialog. The Light surfaces rendered dark under the phone's existing enhanced inversion setting. |
| Previous SmallThingz library | 98 host cases passed across 15 classes at `5368011a93160da66565149ed618ceb9b2995403`. The private device companion `67e19aca74db1779eb0f1f7b8f0805364ec10b2b` passed one 360 dp run. It confirmed the focused native dialog follows the explicit Light or Dark anchor metadata even when the UI-mode configuration disagrees. Window sizing, transparency, dismissal and host focus were checked. |

The isolated device checks used synthetic data. The source inventory and
device outcomes cover different scopes. Live mail provider and OAuth flows
were outside this verification. The private visual app has no Internet
permission, leaving the warm HTTP image-cache probe unverified there.
Static captures and settled-state assertions leave normal-speed visual
transitions unverified. The theme checks retain the phone's enhanced
inversion, so the app's normal Light raster remains unverified. [UI coverage](ui-audit-coverage.md)

## Optimized reader measurements

Four matched pairs alternated baseline-first and candidate-first on the
same phone. Each invocation used a fresh process, the same driver and
the same synthetic long local HTML message at 360 dp, 60 Hz and WebView
153.0.8010.36. The APKs are separate optimized visual producers.

| Producer | Source | APK SHA-256 |
| --- | --- | --- |
| Baseline | `944980bf561930bf34c8e5bf8340b120bd4f48cd` | `7c7a20093e6082f306273e3df6962d3d6ae70504be8c953600d36d3df351b929` |
| Candidate | `bdefc00b8fd8ed50af2e64e0d4fa4ed432e5efd4` | `cc04d181105ef39c4a02bf42048529449b5d77ec54ede1ac26f000a27260489c` |
| Common driver | Shared by both apps | `6c6da58dc2bbf128874e36588f745d655ef8410372ccc693c6a83ad2e7c19eed` |

| Measurement | Baseline | Candidate |
| --- | ---: | ---: |
| Reader scroll frame median | 12.087 ms | 12.308 ms |
| Reader scroll frame 95th percentile | 16.119 ms | 16.180 ms |
| Frames over Android's deadline | 162/1,064 (15.2%) | 170/1,065 (16.0%) |
| Frames over a common 14 ms threshold | 309/1,064 (29.0%) | 342/1,065 (32.1%) |
| Median reported Android deadline | 14.146 ms | 30.003 ms |
| Median time to visible document | 1.182 s | 1.183 s |
| Median time to verified body text | 1.261 s | 1.235 s |
| Median time to verified scrollable parent | 1.262 s | 1.235 s |

Each approximately 751 ms stationary sample had zero reported reader
frames and zero pre-draw callbacks. No callbacks were dropped or delivered
late. The matched runs preserved primary focus and device settings. The
opening results vary by milestone, and the scroll results show no speedup
for this workload.

The retained `optimized-reader-paired-results.json` summary has SHA-256
`43b8cdefc6a2693138cd60b54332adf8c307164a19401a53e0b71ad7bf748f36`.
The current ordinary-device matrix, `candidate31-physical-matrix.json`,
has SHA-256 `6d1b864b94ec436f0eca90dcba17c146e90b62f5142ea03289a2c6bd9ab41544`.

The ordinary Candidate 35 app APK is 59,639,479 bytes, SHA-256
`77adc87553f2a3e9ffe77e16fd655c06938a62a3baea67166d4197c72850f07b`.
Its 10,427,162-byte companion has SHA-256
`91a750b85579ab52ec831399e4476b47a717d0ccba30311c4d245711eec61410`.
The retained `candidate35-physical-matrix.json` has SHA-256
`97886eacc1841383d5c653e5b2e2cdc3d41008cc53f67b775e3e2ed678ba6754`.

### Candidate 35 optimized rerun

Four additional matched pairs used the same baseline APK and common driver.
The optimized Candidate 35 visual producer is
`b0744cc245ecbd0c48c29582277091de7de7ff0c`. Its 13,313,378-byte APK has
SHA-256 `f668cbf711136d0ac006a1f10e276bf4e53b59ede70cced2ca26dcdf713edc0c`.

| Measurement | Baseline rerun | Candidate 35 |
| --- | ---: | ---: |
| Reader scroll frame median | 12.534 ms | 12.724 ms |
| Reader scroll frame 95th percentile | 16.187 ms | 16.436 ms |
| Frames over Android's deadline | 168/1,066 | 146/1,056 |
| Frames over a common 14 ms threshold | 365/1,066 | 357/1,056 |
| Median reported Android deadline | 30.423 ms | 29.831 ms |
| Median time to visible document | 1.181 s | 1.061 s |
| Median time to verified body text | 1.249 s | 1.134 s |
| Median time to verified scrollable parent | 1.250 s | 1.134 s |

In all four pairs the candidate reached the visible document, verified text
and scrollable parent sooner. This is one synthetic local HTML workload on
one phone. The message is a locally stored, 150,142-character HTML fixture.
The paired visible-document savings were 116.9–125.6 ms. Scroll medians and
95th percentiles were slightly higher, and
frames still exceeded both thresholds. All eight stationary intervals
reported zero reader frames and zero pre-draw callbacks. The instrument
reported zero dropped or late callbacks. Primary focus and device settings
were preserved. The retained `optimized35-reader-paired-results.json`
summary has SHA-256
`a66293fb6d31be983604c25a762a6f0c16c8202f5b16800c555e8750b62695aa`.

A separate diagnostic trace showed early reader preparation on a worker from
about 102 to 902 ms after the click, overlapping main-thread view creation
at 108 to 226 ms. The normal extractor ran from 312 to 905 ms and used
about 84 ms of CPU. WebView loading began at about 990 ms. This single trace
confirms the overlap. It does not isolate how much time each component
saved or measure first paint. Trace SHA-256
`2431faea9b76fa9142321c5f873d5d752b448bc2551bdd6f60898085b9363c98`.

### Candidate 32 optimized rerun

Four additional matched pairs used the same baseline APK and common driver
above. The optimized Candidate 32 visual producer is
`e960dc8a34b5044a937d593d6127a2ab188bdd7c`, APK SHA-256
`0a8c23e6fd3f1f99156a2558a04037c18995caa5c35629ec68c919b0697f8009`.

| Measurement | Baseline rerun | Candidate 32 |
| --- | ---: | ---: |
| Reader scroll frame median | 12.294 ms | 12.379 ms |
| Reader scroll frame 95th percentile | 16.100 ms | 16.055 ms |
| Frames over Android's deadline | 237/1,075 | 154/1,076 |
| Frames over a common 14 ms threshold | 326/1,075 | 310/1,076 |
| Median reported Android deadline | 14.000 ms | 29.773 ms |
| Median time to visible document | 1.154 s | 1.160 s |
| Median time to verified body text | 1.234 s | 1.232 s |
| Median time to verified scrollable parent | 1.235 s | 1.233 s |

The Android deadline budgets varied across the two APKs. The common threshold
and elapsed times show no material gain for this workload. Each stationary
interval reported zero reader frames and pre-draw callbacks. The run reported
zero dropped or late callbacks. These counts describe the fixture's
instrumentation. Frames exceeded both timing thresholds during scrolling.

The retained `optimized32-reader-paired-results.json` summary has SHA-256
`516eb8aa8b6b7d3033749a161f77cef377b009e0e355642237a6c1c8305e6a3f`.
The ordinary `candidate32-physical-matrix.json` has SHA-256
`e26d510108473127e917bd26ebd54916340674b1994994b4f39e611b469aa91d`.

A candidate digest bulk-copy change was evaluated separately and left out.
Its Android warm measurement saved about 0.04 ms and used an extra 8 KiB.
The digest implementation in Candidate 32 is unchanged.

The C34 reader prepares selected content early only for fully downloaded,
single-part UTF-8 HTML with identity transfer encoding, without attachments
or PGP. Both entry points handle a missing account ID. If the external avatar
picker is unavailable, the editor provides an inline error and retains Cancel.
The adapted library icon comparison passed six positive cases and rejected
all four negative controls. Only the baseline revision and checkout path
were adapted. The 536 baseline icon blob matches the upstream change's parent,
and the candidate source is `0f563378e3c6967936ace0f0b1aedb0675e4b83c`.
The historical e17 baseline was unavailable, so the original replay remains
unverified. The delivery record above identifies the later signed personal APK.

## Previous shared dropdowns and composer fields

The optimized FOSS debug app from `5475cae35052` was installed on CM as
**0.1.0/code 4**. The in-place update preserved the signer, UID, original
first-install record, data directory identities and foreground focus.

The pinned SmallThingz library adds an Email section. Browsing a list is
reversible. Choosing an option applies it, and Back or outside dismissal keeps
the previous value. Folder choices preserve an unavailable stored value until
the user selects a replacement. Compose From resolves the account and identity
again before it changes a draft. The app also uses the library's joined Subject
and recipient fields and its recipient row styling. All 34 focused host cases
passed. The 20 physical Email runs at 224 and 360 dp included the full sender
addresses and the filled Subject editor. [Verification record](shared-email-dropdowns.md)

## Previous screen, dialog and Compose consistency

The optimized build from `9bd8a698c7671e2bae5eceba512c1aff0daca4e4` is installed
on CM, still **0.1.0/code 4**. Its signer, UID, first-install record and app data
directory identities were preserved.

Compose now has joined recipient and Subject fields, readable narrow-screen
actions and a clean body edge. Shared native styling extends through settings,
setup, folder and identity management, reader menus, recipient popups and
app-owned sheets. Account Name uses the native editor with retained drafts,
validation and scoped Save/Cancel. The drawer and reader adapt to narrow
viewports. The repository guide now requires the shared theme for every
app-owned screen, dialog, popup and transient state.

The broad C6 device matrix passed 39 runs; the final C9 follow-up passed all
10 targeted runs. Later commits only adjust host test fixtures. The installed
optimized artifact passed packaging, component and compatibility checks.
Normal light-theme pixels remain unverified because the DC device retains its
accessibility color inversion. Reader timings are limited to the recorded
synthetic content and device.

See the [verification record](ui-consistency-audit.md),
[screen coverage](ui-audit-coverage.md) and
[dialog and popup inventory](ui-modal-coverage.md) for exact revisions,
test results and remaining coverage limits.

## Previous account settings, folders and Agent access

The installed optimized FOSS debug app is `85a216f64d29`, version
**0.1.0/code 4**. It centers the account avatar and its editing controls,
fixes editor gutters, groups Mail and Privacy settings, and repairs Manage
Folders and Agent access. Opening the active email marks it read without
marking adjacent preloads or overriding a later manual unread action.

The candidate passed 203 focused JVM cases and an overlapping 13-case avatar
follow-up. Actual settings routes and cancellation checks passed on DC's
physical ADB device. Its accessibility inversion prevented true light-palette
captures; the setting was preserved. The signed update installed on CM with
the original signer, UID, version and data directories retained.

See [the full account settings record](account-settings-avatar-access.md) for
artifact identities, physical evidence, retained failures and coverage limits.

## Previous menu, search and reader follow-up

The installed optimized FOSS debug app is `1c82d8d92249`, version
**0.1.0/code 4**. It includes consistent menu icons, inline toolbar search
and faster settled reader-body display in the measured synthetic case.
All 64 focused JVM tests passed. Runtime checks ran on the DC-connected
physical ADB device; CM received the signed update for user review.

See [the complete follow-up record](menu-search-reader.md) for the 18-opening
comparison, physical UI results, exact artifacts, retained failures and limits.

## Previous mail navigation and settings increment

Email remains **0.1.0**, version code **4**. The installed app was built from
`df2d255ac4685a0f12fa8dda5971a768bc288061` (tree
`4eb0ae3dde06183eee454371a4bc280e2d0b96a1`).
Build, test and device evidence below carries its own revision.

### Changes

- Updated the vendored SmallThingz Native UI source. The manifest records
  library commit `b813794d77524592e9db9089dd5513c0d656093f`.
- Updated the home toolbar and menu, search focus, drawer, message rows and
  selection footer. Folder navigation preserves its reader/list relationship
  through restored state. The message reader keeps the selected message
  visible, reuses adjacent page containers and releases detached resources.
  Native XML reader labels initialize Android scrollbars only when requested.
- General Settings loads the selected page and keeps search destinations
  aligned with the split preference resources. Adaptive dropdowns and
  dependent controls follow native settings styling and system animation settings.
- Account Settings exposes mailbox name, avatar, reading and search controls,
  notifications and folder destinations. Composition shows quote options
  when quoting is enabled and keeps replies above the quoted text across
  runtime, storage and compatible import.

### Verification

| Scope | Result |
| --- | --- |
| Optimized debug build | `df2d255ac4` FOSS debug assembly exited 0 in 40s. The packaging task was rerun. The packaged APK passed its static audit with zero ZIP gaps. |
| Focused JVM tests | `0f1f1f68f4`: 16 legacy storage and eight account-settings writer cases passed. `12cb386d9a`: 56 account-settings, 35 drawer and four native button cases passed. `d11864438a`: 104 of 106 legacy UI cases and 23 of 24 native UI common cases passed. `df2d255ac4`: 31 passed in 19s with zero failures, errors or skips. This retry covered one MessageListLiveData, ten NativeAttachmentRefresh and twenty NativeXmlTextView cases. |
| Isolated physical Android | Twelve `d11864438a` fixtures passed: reader, sort, Display, Interaction, drawer, account root and notifications, avatar editor, quote controls, Inbox, main Settings, retained list restoration and mailbox privacy. The two isolated QA packages were removed after preserving the evidence archive. |
| Personal installation | The signed optimized update installed successfully over `app.smallthings.email.debug`. The signer, UID 10605, version 0.1.0/code 4 and first install time (2026-11-23 06:37:19) were retained. |
| GitHub | GitHub and Git remote HEAD both identified `main` as the default and only remote branch after publishing the tested code. Eighteen `archive/` tags preserve the exact former branch tips. All 15 routine Dependabot PRs were closed. Routine version-update PRs are disabled. Security alerts and automatic security updates remain enabled. |

The reader test verified the visible subject and exact synthetic body.
The Display test selected Full, restored Contextual and exercised dependent
contact-picture controls. The Interaction test selected Previous and restored
Message list. Reviewed `d11864438a` PNGs show the reader, Display including
its split-screen dropdown, and the date-format popup. Sort, drawer, account
root and avatar editor PNGs were reviewed at `12cb386d9a`. The private display
did not expose a service accessibility root to the fixture. Service-level
accessibility behavior remains unverified.

| Artifact | Bytes | SHA-256 |
| --- | ---: | --- |
| Optimized FOSS debug, unsigned, `df2d255ac4` | 13,118,007 | `85e5498fbfbe0e6cdffe7458e62e51d0577ad608d88a29f32ee480e1b05a6b01` |
| Optimized FOSS debug, signed and installed, `df2d255ac4` | 13,189,802 | `7e4c1806c29e3354fc5aab6a943f04e0f7e81f0fc2f220e1a953613ec7f6f4cc` |
| R8 mapping, `df2d255ac4` | 65,090,263 | `b320f7cf3b056436f1a79b1908cd2a56ae9d799d90fabafca92bf7fba737ef07` |
| Visual app, `d11864438a` | 60,254,678 | `27d375fcad79a0243993fb374e8a12b55da2d8bee99427d42fd31c0a01d9de64` |
| Visual AndroidTest, `d11864438a` | 10,342,858 | `fbaf6f4628f29da540f21c1d2aae229a4eb1f3db8a176bccf88e4fb67bf07fbc` |
| `d118-device-evidence.tar.gz` | 6,023,250 | `dc0f3bd9a2022d0ef026b31717db4debbec8ba3d194470f8788b0b46dcbf4cc8` |

The `df2d255ac4` package audit checked native XML constructors and layouts
and the recorded Java serialization names in packaged DEX and R8 output.
Build validation manifest `validation-manifest-df2d255ac468.json` has
SHA-256 `b1c07d0bb7b8bf67088d0471fb866eb8f249a45bcb8ad75cd94ae0bb5dc9deb2`.

The initial `8e91230c4b` compile failed to resolve NativeXmlButton resource
attributes (exit 1, 7m 8s). `0f1f1f68f4` resolved them and assembled the
isolated visual APK and its instrumentation APK (exit 0, 12m 11s). Its
combined optimized-build and focused-test command failed (exit 1, 4m 23s).
The account-settings and legacy UI unit-test sources failed compilation.
Three of four NativeXmlButton cases failed. `1d354d8ec2` corrected the
message-list fixture and composition assertions.

The `12cb386d9a` visual and focused-test command finished in 11m 38s. The
legacy UI test task reported eight completed cases, with one failed and one
skipped. A thread dump from the test worker showed a simulated animation
loop in which the clock never advanced. The worker was deliberately stopped
and exited 143. The failure at `MessageListAdapterTest.kt:693` was the
multiline preview height assertion. `d11864438a` corrected the fixture
clock, switched the wrapping fixture to native text rendering and added a
bitmap-backed regression for foreground drawing.

The `d11864438a` focused command exited 1 after 1m 26s. Native UI common
reported one failed case out of 24 (fixed line-height test fixture).
Legacy UI reported two failed cases out of 106. One failed a message-list
coalescing expectation. The other encountered an uninitialized logger in
the attachment test fixture.

The only changes from `d11864438a` to `df2d255ac4` are the three
JVM test fixtures listed above. The production and AndroidTest trees have
no changes between those revisions.

The historical old-producer ART Java and nested Bundle/Parcel check was
unavailable for replay. Its producer APK and compiled v2 verifier were
absent from the documented CM and RD locations. The earlier compatibility
results retain their original build labels. [Historical serialization proof](../release-verification/recipient-serialization-r8.md)

The physical runs used synthetic accounts, with no live provider login or
mail sends. A same-device baseline speed improvement was not measured.
Historical APK sizes, visual captures and serialization proof remain attached
to their original revisions.

### Historical Google and settings increment

The application revision built in this increment was `b41b3dbd`. The later
commits in that increment updated dependency baselines and documentation.
The version was **0.1.0/code 4**.
The optimized debug update was installed on CM, and all eight QA packages
were removed after that run.

#### Changes

- **Sign in with Google** uses trusted Google discovery to launch the existing
  browser OAuth flow once, including hosted domains. Client IDs, profiles and
  callback URIs remain unchanged.
- Main settings directly expose Display and Interaction. Swipes are inline;
  identity/client/time-zone preferences are per mailbox; Incognito keyboard
  remains global. The [complete ledger](settings-simplification.md) records
  removals, fixed defaults and retained capabilities.
- Compose stays available, contact names use native theme colors, and the
  duplicate account Notifications entry is removed.
- Back glyph centering uses the `3705e1b8` local-origin drawable painter.
  `4894cc1` adds crisp shared-vector dropdown chevrons and shorter option
  labels; `b41b3dbd` routes after-delete and mark-unread choices through
  existing native dropdown rows, preserving keys, values and callbacks.
- `4894cc1` removed unused Google support copy and 101 translated strings
  (15,896 source bytes). Earlier adapter cleanup removed 275 lines
  (11,614 source bytes). These are source counts, not APK or speed measurements.
- Bounded static-window settling preserves ownership, privacy and stability
  checks. System animation settings were not changed.

Licensing and required dependency attribution remain intact. Current-format
mail/account data, compatible `.k9s` import/export and requested OAuth/client
identity values remain preserved. Six dependency baselines were regenerated
with the official offline task; the metadata update does not rebuild the APK.

#### Actual final qualification

| Scope | Result |
| --- | --- |
| Build | All five APK assemblies passed across QA/main phases. Main exit 0 in 28m 1s; source inputs stable. |
| Full release lint | Zero errors, 4,087 warnings, two hints. |
| Final Interaction capture | One invocation passed. Root and council accepted both full-width native dropdown rows without visible overlap/clipping. |
| Signed-debug compatibility | One actual run passed in 3.521s: eight Java recipient cases, four crypto states, real nested Bundle/Parcel restoration and both identity layouts. |
| Personal installation | `pm install -r` returned Success/0; actual installed APK hash matched. Package, certificate, UID 10605 and version retained; no data clear, uninstall or personal-app launch. |
| QA cleanup | All eight QA package IDs verified absent after testing and after the personal update. |

The final capture covers dark 360×504dp, font scale 0.9, en-AU, API 36.
Notification actions begins below the fold. Popup opening/selection, other
locales/font sizes, complete UI and animations are outside that static proof.
The compatibility proof covers synthetic serialization, not live account data
or Application/Activity/View lifecycle. No new runtime tests ran inside the
build; the historical nine toolbar cases retain their bounded evidence scope.

#### Artifacts

| Artifact | Signed bytes | SHA-256 |
| --- | ---: | --- |
| Release | 7,619,047 | `b873bf7e9f25d76769017bfdc0bd9c4c42038d5aa5920fe833b6369c87cc9e9a` |
| Optimized debug, installed | 13,144,044 | `5d39ab3ffede1b8ad1c85a9884c1d868edd0ef13eaa46e0852a33f2eb6b6176f` |

Compared with the same-variant `54f10a7e` signed candidates, release is 8,136
bytes smaller and debug 4,012 bytes smaller. Resources account for 48.37% and
DEX 45.31% of the signed release. The additional compressed DEX in debug explains
91.39% of its 5,524,997-byte gap from release. These are artifact measurements,
not performance gains. [APK_SIZE.md](APK_SIZE.md) records exact composition.

The fresh release graph contains 160 external and 109 project artifacts, with
none of the checked Compose, Glance, Google Material or NavigationUI families.
Packaged DEX/R8 checks and exact legal-asset checks passed for release/debug;
no fresh debug dependency graph is claimed.

#### Earlier evidence and preserved failures

- `4a1cf067`: nine JUnit invocations, six passes/three failures. Home, mailbox
  privacy, Display, Interaction, later Google OAuth and initial Google entry
  supplied six reviewed PNGs. Main Settings failed settling twice; Motion
  missed its timely committed-frame check and supplied no PNG.
- `4894cc1`: four static captures passed. Root/council accepted main Settings,
  Display and later Google OAuth. Interaction was still crowded despite its
  capture pass; the final dropdown correction resolved that observed finding.
  A separate pre-input lease stop was not a JUnit invocation.
- The `4894cc1` main build was interrupted; exit and full-lint outcomes remain
  unknown. Its preserved release/MCP APKs were historical `54f10a7e` files,
  not fresh outputs. They were not substituted for the final artifacts.
- The nine-case toolbar pass at `3705e1b8`, earlier 48-case/193-case checks,
  MCP preview and standalone theme captures keep their original labels.
  Overlapping counts are not added.

Home/mailbox/initial-Google evidence remains `4a1cf067`; the later Google
renderer evidence remains `4894cc1`. No full current-revision UI cohort or
animation pass is inferred.

#### Receipts and remaining limits

The historical main records are in `build/termux/evidence/rd-qualification-b41b3db-main/`:
`extracted/completed-receipt.json` (SHA-256 `9953ae89d6bc382e89c4d034ca9edafcde6d69ee999fd3cfe7daba5733b9562c`),
`signing-index.json`, `signed-size-summary.json` and `installed-receipt.json`.
The installation receipt is `e6d7e674575ff4e52c98d9f85242f7d2c8c8ecc47b2763fb36a6e5f6a9c2cfe5`.

The exact signed-debug proof is
`build/release-serialization-compatibility-stage/b41-debug-proof-1/final-summary.json`
(SHA-256 `776c123fb286bc4e4bf821cf57141d1602be7d93ddfbfe4f7b3fe96f6b00b402`).
The final UI/cleanup summary is
`build/termux/device-verification/visual-pair-b41b3db-actual/final-summary.json`
(SHA-256 `1764786b94624fc8339ceee79c82e7f29762b9449970deece22ba82b4596c389`);
it links the exact PNG, metadata, retention and run receipts.

Browser OAuth remains available with or without Play Services. Native Play
Services authorization requires a verified Google registration for this app's
package and signer plus mail-scope authorization; an identity token is insufficient.
The installed Google callback resolves to exactly one expected AppAuth receiver,
but that proves registration only. Live Google completion and resolution of the
reported browser-return failure remain unverified. See [Google sign-in](google-sign-in.md)
and the [callback investigation](../bugs/oauth-callback-routing.md).

No real email was sent. Complete UI parity, animation behavior, all upstream
bugs fixed, faster startup and lower memory use remain unverified.
