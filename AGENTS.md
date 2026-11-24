# Agent guide for Email

This repository is a complete Android mail-client fork in active migration.
User instructions take precedence over inherited upstream conventions.

## Product and architecture

- Temporary product name: Email. Application ID: `app.smallthings.email`.
- Pin every app variant to visible version `0.1.0` and internal version code `4`.
  Change neither without explicit user instruction. Do not add automatic bumps,
  branch/date/CI version overrides, or beta/daily/debug version-name suffixes.
- The app module is `app-email`; the coordinated namespace rename is applied.
- Use SmallThingz Native UI and native Android Views. Do not introduce Jetpack
  Compose or new Compose dependencies. Remove obsolete UI only after preserving
  the corresponding working behavior.
- Preserve the mail engine, offline data, account settings, backup and compatible
  import/export. Keep authentication, synchronization and message rendering functional.
- Modernize and reskin the UI using Reverb guidance and the native SmallThingz
  library. Keep the home screen and email list close to their original layout and
  behavior. The later reskin request supersedes global pixel-identical parity;
  preserve familiar navigation, accessibility and working mail flows.
- Keep product copy short. Do not add explanation banners, affiliation claims or
  promotional disclaimers.
- Main settings expose former General submenus directly. Backup, import/export
  and account-specific settings remain. Get Help, Support and About are absent.
- Do not add telemetry, analytics, donation prompts or upstream promotional links.

## Requested settings behavior

- Use the actual SmallThingz library theme selector and its native settings styling.
  Application theme is the sole choice; message reading, composition and previews
  follow its effective theme, including changes to the system theme.
- Follow system animation settings and retain accessibility font scaling.
  Layout density is always compact; volume-key navigation is disabled.
- Show swipe actions directly within Interactions, without a separate submenu.
- The application-wide background-sync switch is fixed on. Preserve account-specific
  polling intervals, folder synchronization rules and Android scheduling constraints.
- Debugging menus, search results and entry points are available only in debug builds.
  Release builds must never enable sensitive logging, including through imported
  preferences or old persisted settings.
- Enforce fixed choices in runtime consumers and preference/import boundaries,
  rather than only hiding controls. Keep existing backup formats and wire keys
  compatible while normalizing unsupported choices.

## MCP connection permissions

- Provide configurable permissions per MCP connection for read, draft, edit, send
  and delete actions. Each action supports allow, ask or deny.
- Enforce the connection's action permission at execution, not only in the UI.
  Ask requires approval before the operation proceeds; deny blocks the operation.
  Keep approvals tied to the connection, final operation payload and relevant
  account/message revision; revalidate permissions before committing a side effect.
  Settings import/export must not restore MCP credentials, approvals or grants.
- Do not send real email during this implementation session. Use isolated test
  data and test doubles for send and other destructive-operation verification.
- Preserve existing authentication fixes, account storage and compatible settings
  import/export while adding MCP access. Do not introduce Compose or telemetry.

## Compatibility and provenance

- Preserve LICENSE, NOTICE, COPYING, dependency licenses and required copyright
  attribution exactly. Keep source provenance separate from product UI.
- Preserve settings backup formats, serialized schema names, stored keys and
  compatible import behavior. The legacy `.k9s` extension and `k9settings` XML root
  are compatibility identifiers, not display branding.
- Remove historical app/database upgrade chains and initialize the current schemas
  directly for new stores. Keep existing current-format data readable; never reset,
  delete or recreate user data to handle an unsupported schema or an open failure.
- Preserve the user-requested existing OAuth registrations, callback URIs, client
  profiles, User-Agent and protocol identity preset values exactly. Do not invent
  replacements. Local packages and display branding may change independently.
- Never log credentials, tokens, email content or personally identifying data.
- Keep upstream issue snapshots, reference APK evidence and council review source
  records accurate. Do not rewrite their historical identities to describe the fork.
- Preserve API/internal module boundaries where practical. Architecture changes
  authorized by this fork may replace upstream Compose-specific boundaries.

## Working on the shared checkout

- Read relevant code and docs before editing. Confirm file ownership with other
  active agents; avoid simultaneous edits to shared build, navigation or resources.
- Edit source in the connected CM/Termux checkout and push committed revisions to Git.
  Build only on RD in /mnt/downloads/dev/ai/email; keep each running build on its exact
  checked-out revision. Transfer APKs back to CM for signing, installation and testing.
  Keep signing keys on CM. Do not modify Injector, Control or shared library checkouts.
- Keep changes focused and reviewable. Delete obsolete modules only after removing
  callers, dependency edges and build includes.
- Do not run `scripts/rename-fork.py --apply` while other authors or builds are active.
  The parent coordinates the final rename after reviewing its dry-run mapping,
  collisions and compatibility exceptions.
- Preserve unrelated user changes. Do not reset work or remove device/account data.
- The installed debug app is personally used. Do not run synthetic fixtures against
  it, clear its data or uninstall it. Use a separate visual-test application ID and
  test package; that build must not register the personal app's OAuth callbacks.

## Build and verification

- Prioritize frequent builds over broad test suites during the migration.
- Do not run Gradle builds on CM. On RD use a supported JDK (currently JDK21) and
  `./gradlew -PunsignedDebug=true :app-email:assembleFossDebug`. Add
  `-PoptimizeDebug=true` for the optimized debug artifact; ordinary debug remains unminified.
- Verify APK SHA-256 after RD-to-CM transfer. Sign on CM with the existing key and
  preserve package, certificate, version and user data when updating the installed app.
  Use the physical CM device for Android runtime/UI testing; do not use emulators.
- Use focused tests for changed state transitions, serialization, account data,
  authentication, import/export and lifecycle behavior. Add regressions for real
  bugs; do not spend early cycles mirroring trivial implementation details.
- Validate the built app on device. Review the reskin against Reverb guidance,
  and compare home/email-list behavior with the original reference. Do not claim
  pixel parity or completed UI coverage without matching evidence.
- Measure the actual optimized APK before claiming size or performance improvements.
- Obtain independent council review of architecture, data/authentication, navigation
  and UI parity. Resolve high-impact findings before declaring the fork ready.
- Report exactly what built and what was tested, with material blockers and remaining
  gaps. Never describe unverified functionality or pixel parity as complete.

## Current state

The built application revision is b41b3dbd; subsequent changes are limited to
dependency baselines and documentation. Version remains 0.1.0/code 4. All five
APK assemblies succeeded across the QA/main phases. Main finished exit 0 in
28m1s; full release lint passed with zero errors, 4,087 warnings and two hints.
The build ran no new runtime tests; retain the historical nine toolbar cases
only within their recorded bounded source-equivalence scope.

Signed release is 7,619,047 bytes. Signed optimized debug is 13,144,044 bytes
(SHA-256 5d39ab3ffede1b8ad1c85a9884c1d868edd0ef13eaa46e0852a33f2eb6b6176f).
That debug APK passed one actual Java/nested-Bundle compatibility run and was
installed using pm install -r. Package, signer, UID 10605 and version were retained;
no data clear, uninstall, new app or personal-app launch occurred. All eight QA
packages were verified absent after the update. Callback resolution matched
exactly one expected AppAuth receiver; this is registration evidence, not live login.

The b41 Interaction capture passed and root/council accepted its full-width
native dropdown rows in the observed dark 360x504dp/font0.9/en-AU/API 36 view.
Popup selection, below-fold Notification actions and full UI remain unqualified.
Earlier 4a1cf067 and 4894cc1 captures retain their own labels; the latter's
Interaction capture passed but visual crowding prompted the final correction.
Back centering came from the 3705 local-origin painter; crisp dropdown chevrons
came from 4894's shared vector. The 4a Motion capture failed and is not animation proof.

Six dependency baselines were regenerated with the official offline task;
this metadata-only update does not create new APKs. The interrupted 4894 main
build has unknown exit/full-lint status; its stale release/MCP APKs are not
4894 outputs. Preserve licensing, current-format data, compatible backups and
requested OAuth values. Live Google completion, full UI/animation coverage,
all-bug resolution and speed/memory gains remain unverified.
See docs/verification/latest-increment.md and current-fork-status.md.

## Commit attribution

- Create incremental local commits for this fork as Snyam Brar using
  92444995+ItsMeSamey@users.noreply.github.com.
- Include Co-authored-by: Codex <codex@openai.com> in each commit message.
- Preserve upstream commit authorship. Only correct authorship on commits created
  during this fork work when needed; do not rewrite unrelated or upstream history.
- The coordinating parent owns staging and commits in the shared checkout.
