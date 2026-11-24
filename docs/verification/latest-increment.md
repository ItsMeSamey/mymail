# Shared Email dropdowns and composer fields

The optimized FOSS debug app from `5475cae35052` is installed on CM as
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
