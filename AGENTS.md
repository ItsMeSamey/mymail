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

Current source is 0c48b9bc, committed and pushed. Production remains 058929ec;
the five-file successor changes AndroidTests only. Neither revision has a new
build result; the prepared 058929ec run was superseded before launch. Latest completed 54f10a7e produced five APKs and passed full release
lint (zero errors, 4,088 warnings, two hints). Its 13 selected bodies completed:
11 passed, two failed, none skipped; normal exit 1. Both original popup
assertions and all five menu-contract cases passed. The search-focus production
fix and Back test-selector correction are in 058929ec; eight toolbar cases
await rerun. First run those eight cases and app FossVisualAndroidTest Kotlin
compilation, then assemble five APKs and run full lint if that phase passes.

54f10a7e signed candidates are release 7,627,183 bytes and optimized debug
13,148,056 bytes; neither is installed over the personal app. Installed debug
remains 08e6098, version 0.1.0/code 4, 13,160,344 signed bytes. Keep historical
48-case, 193-case and saved-state results bound to their actual artifacts.

Actual retained captures passed for the DBF private-display MCP preview and
54f10a7e Home/standalone light/dark theme selectors; root and council reviewed
the images. Display capture failed because UiAutomation excludes the private display;
Motion stopped on a known read-only fixture label before animation. Neither
produced a PNG or established a product defect. The reviewed AndroidTest
corrections now validate retained windows for named fixtures and permit only
the known localized no-certificate placeholder. A distinct google-signin-entry
fixture renders the initial email-address screen with inert blank input.
Compilation/runtime verification remain pending. A main-settings preflight
stopped before instrumentation on unavailable foreground-window metadata;
it supplies no Settings result. The visual QA pair remains installed and was
last observed stopped; fresh reconciliation is pending. MCP QA was removed. No full settings/UI, live Google, real-send or performance pass follows.
See docs/verification/latest-increment.md and current-fork-status.md.

## Commit attribution

- Create incremental local commits for this fork as Snyam Brar using
  92444995+ItsMeSamey@users.noreply.github.com.
- Include Co-authored-by: Codex <codex@openai.com> in each commit message.
- Preserve upstream commit authorship. Only correct authorship on commits created
  during this fork work when needed; do not rewrite unrelated or upstream history.
- The coordinating parent owns staging and commits in the shared checkout.
