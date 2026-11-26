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
- Apply the shared SmallThingz native theme to every app-owned screen, dialog,
  popup, sheet, picker, confirmation, error and loading state. Audit every call
  site and theme its complete content: padding, typography, surfaces, state
  colors, actions and scrolling. Record Android- and provider-owned surfaces
  separately in the verification ledger.
- Use the library's retained Email dropdown for single-value choices. Open it
  directly from its field instead of wrapping a dropdown in a dialog. Browsing
  options must not persist changes; commit an explicit selection through the
  existing owner and rebind authoritative state. Keep editors, multi-choice
  drafts, confirmations and progress in their appropriate sheets.
- Reusable mail presentation belongs in `smallthingz.ui.email` in the shared
  Kotlin UI library, alongside Common and Reverb. Email owns content, stable
  identities, validation, persistence and account/message operations. Consume
  shared components rather than copying their paint, layout or motion.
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
- Opening the active message marks it read. Preserve explicit manual unread actions
  and leave adjacent preloaded messages unread; old account settings and compatible
  backups must not disable the fixed mark-on-open behavior.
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
- Develop and compile in the connected cloud environment under /workspace and push
  committed revisions to Git. Do not use the connected DC/RD PC for development,
  compilation or build storage. Keep each running build on its exact checked-out
  revision. Reuse the installed toolchain and one dependency cache; preserve source,
  evidence and live jobs when removing obsolete build outputs.
  Check cgroup CPU/memory limits and available disk before each build lane. The
  current cloud instance has 2 CPUs and 8 GiB RAM; override the repository's 10 GiB
  JVM defaults. The qualified local builds used a 3 GiB Gradle heap, a 2 GiB Kotlin
  heap and at most two workers, with APK packaging serialized to one worker.
  Run Android tests only through a currently authorized physical-device connection,
  respecting the user's stop on DC/RD access and the device's active owner.
  Transfer the final APK from the cloud environment to CM for signing and installation.
  Keep signing keys on CM. Do not modify Injector or Control. For explicitly
  requested shared UI work, use an isolated library checkout and separately
  reviewed commits, preserve other consumers, and update Email's exact source pin.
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
- Do not run Gradle builds on CM or the connected DC/RD PC. In the connected cloud
  environment use a supported JDK (currently JDK21) and
  `./gradlew -PunsignedDebug=true :app-email:assembleFossDebug`. Add
  `-PoptimizeDebug=true` for the optimized debug artifact; ordinary debug remains unminified.
- Verify APK SHA-256 after cloud-to-CM transfer. Sign on CM with the existing key and
  preserve package, certificate, version and user data when updating the installed app.
  Use a currently authorized physical ADB device for Android runtime/UI testing;
  reserve CM for the final installation. Do not use emulators or resume stopped
  DC/RD access without a new user instruction.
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

Email remains 0.1.0, version code 4. The verification documents below record the
actual installed revision, artifact identity and bounded build/device results.
Keep each result attached to the revision and variant that produced it.
GitHub's default and only remote branch is main. Former tips have archive tags.
The historical ART serialization replay requires a producer APK and
compiled verifier that were absent from the available checkout artifacts.

Preserve licensing, current-format data, compatible backups and requested
OAuth values. Build, test, device and historical receipts are in
docs/verification/latest-increment.md and docs/verification/current-fork-status.md.

## Commit attribution

- Create incremental local commits for this fork as Snyam Brar using
  92444995+ItsMeSamey@users.noreply.github.com.
- Include Co-authored-by: Codex <codex@openai.com> in each commit message.
- Preserve upstream commit authorship. Only correct authorship on commits created
  during this fork work when needed; do not rewrite unrelated or upstream history.
- The coordinating parent owns staging and commits in the shared checkout.
