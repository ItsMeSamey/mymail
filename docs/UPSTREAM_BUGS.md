# Upstream issue verification ledger

Source: thunderbird/thunderbird-android, read with authenticated gh CLI. This is a local ledger; no upstream issues were changed. The personal fork supplies OAuth/user-agent changes only; its issue tracker is not the source of this bug work.

Snapshot contains **1078 open issues**, excluding pull requests. They are not all bugs: 434 have an enhancement label, 264 are unconfirmed, 10 have a crash label, 13 security and 7 performance. Labels overlap and do not prove applicability.

The full issue bodies are in [upstream-open-issues.json](verification/upstream-open-issues.json). Per-issue assessment/status for every snapshot entry is in [upstream-triage.json](verification/upstream-triage.json). Unreviewed reports remain explicitly deferred, not fixed.

A fix can be marked verified only after a failing regression is demonstrated before the change, passes after it, and an independent council reviewer records acceptance. A removed feature or unsupported old OS is **not applicable**, not an upstream fix. Static source inspection alone is not runtime reproduction.

| Issue | Report | Local status | Owner |
|---|---|---|---|
| [#11939](https://github.com/thunderbird/thunderbird-android/issues/11939) | Account avatar images are never deleted | focused-tests-passed-account-removal-pending | fix_avatar_cleanup |
| [#11924](https://github.com/thunderbird/thunderbird-android/issues/11924) | Onboarding skips PermissionsScreen (Contacts & Notifications) after adding an account | investigating | council_navigation |
| [#11916](https://github.com/thunderbird/thunderbird-android/issues/11916) | OAuth authentication error display does not work in release builds | investigating | unassigned |
| [#11907](https://github.com/thunderbird/thunderbird-android/issues/11907) | Crash when reading a removed notification channel | focused-tests-passed-device-pending | fix_notification_channel |
| [#11895](https://github.com/thunderbird/thunderbird-android/issues/11895) | CR/LF not working in Signature editor | investigating | unassigned |
| [#11893](https://github.com/thunderbird/thunderbird-android/issues/11893) | Archive-folder dialog strings are in the wrong language in 8 locales (Arabic folder holds Welsh, Belarusian holds Japanese, ...) | fixed-verified-local | upstream_bug_triage |
| [#11867](https://github.com/thunderbird/thunderbird-android/issues/11867) | RuntimeException in FundingReminder | not-applicable-to-fork | unassigned |
| [#11828](https://github.com/thunderbird/thunderbird-android/issues/11828) | Critical Bug: Partially downloaded email is permanently lost/deleted when pressing the back button | investigating | unassigned |
| [#11817](https://github.com/thunderbird/thunderbird-android/issues/11817) | IMAP BODYSTRUCTURE parsing exception aborts INBOX sync for messages with PDF attachments | investigating | unassigned |
| [#11794](https://github.com/thunderbird/thunderbird-android/issues/11794) | Enabling Unified Inbox doesn't take effect until application restarted | investigating | unassigned |
| [#11757](https://github.com/thunderbird/thunderbird-android/issues/11757) | "Missing server capability: AUTH PLAIN" when the SMTP EHLO AUTH line ends with a trailing space | parser-and-transport-tests-passed-account-flow-pending | fix_smtp_auth |
| [#11656](https://github.com/thunderbird/thunderbird-android/issues/11656) | Body text of a large draft is cut off when editing, and the missing part is lost on save | focused-tests-passed-device-pending | fix_incomplete_draft |
| [#11275](https://github.com/thunderbird/thunderbird-android/issues/11275) | User is still kept on the Add an account screen after successfully adding an account via QR code on TfA 22.0b1 | investigating | unassigned |
| [#10760](https://github.com/thunderbird/thunderbird-android/issues/10760) | [Message Reader - MessageWebView]: Tall HTML emails truncated on API < 28 when content exceeds WebView rendering limit | not-applicable-to-fork | unassigned |
| [#9077](https://github.com/thunderbird/thunderbird-android/issues/9077) | Sudden crashed by a NullPointerException after discarded an message | focused-tests-passed-device-pending | fix_detached_message_action |
| [#8532](https://github.com/thunderbird/thunderbird-android/issues/8532) | Crash when long pressing data URL encoded large image | focused-tests-passed-device-pending | fix_data_uri_menu |

## Verification evidence

Preserved deduplicated focused-test evidence: **155 passing, 12 failing, 0 skipped**. The 12 failures are composer fixture-construction failures before draft-preservation assertions. This total spans the fork and is not an upstream-fix count. Evidence: build/termux/evidence/deduplicated-test-results.json.

These are historical executions at the preserved XML timestamps. Later reskin, storage, MCP, privacy and UI changes are not covered by the prior 155-pass total; affected current-source checks remain separately queued.

- #11893 — **fixed-verified-local**: resource regression reproduced 157 failures before, then 3 passing tests; all eight changed locale XMLs passed AAPT2 compilation. Independent council_ui review accepted the fix. Evidence: docs/verification/upstream-11893-council.json and associated before/after/AAPT2 logs. Device validation of affected locales remains pending; an app build does not establish visual parity.
- #11757 — **parser-and-transport-tests-passed-account-flow-pending**: The actual-source parser verifier reproduced before 5/16 then after 16/16 separately. Project JUnit now passed parser 43/43 and transport 39/39, including the reported vendor AUTH exchange; zero failures/errors/skips. No pre-fix project transport run or real provider/account-flow verification is claimed. Evidence: build/termux/evidence/focused-final-scope-retry2/ and per-suite XML paths in verification/upstream-triage.json.
- #11907 — **focused-tests-passed-device-pending**: All five notification-channel cases passed with zero failures/errors/skips. Independent source review remains accepted. The before-fix runtime baseline was never executed; no red-to-green claim. Device settings reproduction remains pending. Evidence: build/termux/evidence/focused-final-scope-retry2/ and per-suite XML paths in verification/upstream-triage.json.
- #11939 — **focused-tests-passed-account-removal-pending**: Filesystem 10, datasource 5, avatar update 8, general settings 7, view model 8 and import writer 8 all passed: 46 tests across 6 suites, zero failures/errors/skips. AccountRemover orchestration/failure paths, device lifecycle and process-death during durable commit remain unverified. Original baseline assertions never ran; no red-to-green claim. Evidence: docs/bugs/11939.md and per-suite XML paths in verification/upstream-triage.json.
- #9077 — **focused-tests-passed-device-pending**: Four actual-fragment tests passed (24 action/capability scenarios), zero failures/errors/skips. Council accepted both guarded implementations. No executed pre-fix baseline or original device-sequence reproduction is recorded. Evidence: docs/bugs/9077.md and per-suite XML paths in verification/upstream-triage.json.
- #8532 — **focused-tests-passed-device-pending**: Four production context-menu callback tests passed using the exact upstream fixture, zero failures/errors/skips. Bounded titles and preserved targets are checked; real WebView/menu responsiveness and the reported device ANR remain unverified. Evidence: docs/bugs/8532.md and per-suite XML paths in verification/upstream-triage.json.
- #11924 and #11275: the native port changed affected routes; council must verify setup/QR success reaches permissions/mailbox rather than assuming a rewrite fixes it.
- #11656 — **focused-tests-passed-device-pending**: composer 13/13 passed, plus prior helper 7/7 and builder 3/3: 23 focused cases across recorded runs. Real synthetic Activity/editor/MIME-builder/save behavior is exercised with controlled database/network/decode boundaries. No original-truncation pre-fix baseline, live-provider, device-rendering or animation validation is claimed. Evidence: docs/bugs/11656.md and build/termux/evidence/composer-terminal-check/.
- #11828 and #11817 involve potential data loss/sync interruption. They need sanitized synthetic fixtures before a safe fix; no real account data should be modified to reproduce them.
- Provider-dependent OAuth behavior (#11916), live preference refresh (#11794), and signature rendering (#11895) remain unverified.

## Focused upstream test queue and completions

- #11907: `scripts/build-termux.sh :legacy:core:testDebugUnitTest --tests '*NotificationChannelManagerTest'`. Current class: `app.smallthings.email.legacy.notification.NotificationChannelManagerTest`; five cases passed in focused-final-scope-retry2.
- #11757: `scripts/build-termux.sh :mail:protocols:smtp:test --tests '*SmtpResponseParserTest' --tests '*SmtpTransportTest'`. Current package: `app.smallthings.email.legacy.mail.transport.smtp`; all 43 parser and 39 transport cases passed in focused-final-scope-retry2. This is separate from the earlier actual-source parser red/green proof.
- #11656 composer: the final 13-case run passed with zero failures/errors/skips; prior fixture failures remain historical. Helper 7 and builder 3 passed previously.
- #11939 account-removal orchestration/device lifecycle still has no recorded verification. No broad suite or invented test task is proposed for that gap.

## Snapshot status counts

- deferred-enhancement-label: 434
- deferred-unreviewed: 628
- fixed-verified-local: 1
- focused-tests-passed-account-removal-pending: 1
- focused-tests-passed-device-pending: 4
- investigating: 7
- not-applicable-to-fork: 2
- parser-and-transport-tests-passed-account-flow-pending: 1

Local copy-handle ownership and imported-avatar lifecycle findings have separate local records; no upstream issue numbers or resolutions are invented for them.

The [OAuth callback routing defect](bugs/oauth-callback-routing.md) is also a **local port defect**, excluded from upstream counts. The actual first APK failed its routing checker and installed PackageManager lookup; the rebuilt/installed FossDebug APK passes callback checks for the original debug schemes and rejects the wrong release callback. Nine checker tests pass. Authenticated provider completion remains unverified.

The composer teardown-menu guard is another local lifecycle finding: five reproduced failures became 13 passing cases after the narrow guard and an added positive toolbar control. Its evidence is recorded in [the draft-fix record](bugs/11656.md); it is not an additional upstream issue resolution.

This ledger preserves upstream names/links as verification provenance, not product branding.
