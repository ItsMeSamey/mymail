# Agent guide for Email

This repository is a complete Android mail-client fork in active migration.
User instructions take precedence over inherited upstream conventions.
Carry forward the open requests, superseded instructions and evidence boundaries in
[Mail requirements and evidence](docs/requirements.md).

## Active source migration phase

Port all application and UI implementation to Rust; retain required declarative
assets, configuration, licenses and documentation. Do not delete functioning
features merely to remove a language. The current human instruction defers all
builds, tests and runtime verification until the non-Rust implementation cutover
is complete. Source review is permitted. Afterwards, qualify platform behavior
and interaction/visual parity before performance work. Partial ports and source
publication do not establish completion or release readiness.

## Product and architecture

- Temporary product name: Email. Application ID: `app.smallthings.email`.
- Pin every app variant to visible version `0.1.0` and internal version code `4`.
  Change neither without explicit user instruction. Do not add automatic bumps,
  branch/date/CI version overrides, or beta/daily/debug version-name suffixes.
- The app module is `app`; the coordinated namespace rename is applied.
- The latest architecture request covers all UI and non-UI logic in portable
  native code, with thin OS adapters. It supersedes the earlier Kotlin-only
  destination. Build new UI from `SmallThingz/native-ui` and
  `SmallThingz/native-ui-components`. Keep `SmallThingz/kotlin-ui` out of the app dependency
  graph. Use historical snapshots for migration comparisons and leave that
  repository untouched. Verify behavior, accessibility,
  visual parity and measured performance before switching a route. Keep Compose out.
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
  stages the choice. Commit it through the existing owner on activation or a
  completed outside-tap/Back dismissal, matching Reverb; Escape and lifecycle
  retirement discard it. Rebind authoritative state after committing. Keep editors, multi-choice
  drafts, confirmations and progress in their appropriate sheets.
- Put reusable presentation in the private SmallThingz native-ui-components
  library, with Common primitives and separate Mail and Reverb sections.
  The existing `smallthingz.ui.email` implementation is the Mail reference.
  Email owns content, stable identities, validation, persistence and account/message
  operations. Use shared components for their paint, layout and motion.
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

## Latest settings requirements

- Put the application theme selector and search on settings home.
- Always show message stars and starred counts; remove their switches.
- Use proportional text and readable side padding for generated plain-text messages.
  Prefer available HTML while retaining plain-text-only fallback; remove redundant
  reader-format and fixed-width-font switches. Normalize old preferences and
  compatible imports so they cannot disable these choices.

## MCP connections and feature access

- The latest user instruction makes agent access always enabled. Show authenticated
  application connections and revocation, without per-action allow/ask/deny controls.
  Authenticated connections have full application-feature access. Preserve pairing,
  caller authentication and revocation; unknown callers are not authorized.
- Expose background-capable operations through domain APIs and screen, message and
  reply-draft navigation through the navigation owner. Respect Android background
  activity-launch requirements and report honest outcomes when opening is unavailable.
- Revalidate connection identity/revocation and relevant account/message revisions
  before side effects. Settings import/export must not restore MCP credentials.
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
- Keep Mail in the single `:app` Gradle project. Use its existing packages to separate engine, storage and presentation responsibilities.

## Working on the shared checkout

- Read relevant code and docs before editing. Confirm file ownership with other
  active agents; avoid simultaneous edits to shared build, navigation or resources.
- Develop and compile in the connected cloud environment under /workspace and push
  committed revisions to Git. Do not use the connected DC/RD PC for development,
  compilation or build storage. Keep each running build on its exact checked-out
  revision. Reuse the installed toolchain and one dependency cache; preserve source,
  evidence and live jobs when removing obsolete build outputs.
  Check cgroup CPU/memory limits and available disk before each build lane. The
  repository defaults to a 3 GiB Gradle heap and two workers for the 2-CPU,
  8 GiB cloud instance. Kotlin compiles in-process by default. If a build uses
  the Kotlin daemon, its configured heap is 2 GiB. Serialize APK packaging with
  `--max-workers=1` on this instance.
  Run Android tests only through a currently authorized physical-device connection,
  using RD/DC only as an ADB testing connection, never for development or builds.
  Respect that shared ADB device's active owner. The latest user also authorizes
  limited isolated QA in a floating window on CM without queue coordination;
  operate only the test app's own window and preserve every other app and account.
  Transfer the final APK from the cloud environment to CM for signing and installation.
  Use the connectors' native file upload/download tools for transfers, with the
  authorized DC cross-transfer fallback when needed. Do not copy file bytes through
  command text, inline encodings or manually reconstructed chunks.
  Keep signing keys on CM. Do not modify Injector or Control. For explicitly
  requested shared UI work, use an isolated library checkout and separately
  reviewed commits, preserve other consumers, and update Email's exact source pin.
- Keep changes focused and reviewable. Delete obsolete modules only after removing
  callers, dependency edges and build includes.
- Do not run `cargo run --locked --manifest-path scripts/mail-tools/Cargo.toml -- rename --apply` while other authors or builds are active.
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
  `./gradlew -PunsignedDebug=true :app:assembleFossDebug`. Add
  `-PoptimizeDebug=true` for the optimized debug artifact; ordinary debug remains unminified.
- Verify APK SHA-256 after cloud-to-CM transfer. Sign on CM with the existing key and
  preserve package, certificate, version and user data when updating the installed app.
  The enrolled signer for `app.smallthings.email.debug` has certificate SHA-256
  `3e6629d02babed0ae3dea806b4037ed1bff8bd12e3a0301460478b70fdb3527c`.
  On CM, set `profile=/data/user/0/com.termux/files/home/projects/mail-release-signer-v1`.
  From the authorized CM root session, supply the absolute input path, the digest
  from the qualified cloud release and a fresh output filename.
  ```sh
  /data/data/com.termux/files/usr/bin/python "$profile/sign-only.py" "$input" "$sha256" "$profile/releases/$filename"
  ```
  The launcher checks the admitted manifest, APK payloads, native alignment and
  signer. Record the signed digest and independently verify the certificate and
  payloads before an in-place update. Read the installed UID before and after.
  Preserve the profile and its two private sibling directories on CM. The
  `mail-signer-recovery-v1` directory holds the backup and `mail-signing-operator-private-v1`
  supplies the unlock configuration for both stores. Use `--recovery-store` to sign
  with the backup. The pinned public tool is `$profile/tools/apksigner-37.0.0.jar`.
  For recovery, transfer `build-tools/37.0.0/lib/apksigner.jar` from the trusted
  Android SDK through the normal CM file channel and verify SHA-256
  `2defad215d7ff52968a409cde528cdaef7918b115e276b8e3378ca7a178e4180`.
  Use a currently authorized physical ADB device for Android runtime/UI testing;
  prefer the RD/DC ADB device for testing, with user-authorized limited CM floating
  QA also available without coordination. CM remains the final installation target.
  Do not use emulators. DC/RD remains prohibited for development and compilation.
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
GitHub's default and only development branch is main. Historical checkpoint refs
and source snapshots are retained outside tracked source.
The synthetic historical ART serialization replay completed five on-device phases for
release 3d783711. Its two historical producers, optimized consumer, reopen and
cleanup receipts are recorded in the verification checkpoint.

Preserve licensing, current-format data, compatible backups and requested
OAuth values. Build, test, device and historical receipts are in
[the installation record](docs/verification/latest-increment.md) and its linked historical status index.

## Commit attribution

- Create incremental local commits for this fork as Snyam Brar using
  92444995+ItsMeSamey@users.noreply.github.com.
- Include Co-authored-by: Codex <codex@openai.com> in each commit message.
- Preserve upstream commit authorship. Only correct authorship on commits created
  during this fork work when needed; do not rewrite unrelated or upstream history.
- The coordinating parent owns staging and commits in the shared checkout.
