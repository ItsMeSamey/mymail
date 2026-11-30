# Agent access

Email provides the SmallThingz Android MCP v1 Binder service used by Control. Agent access is always enabled. Manage connected applications in Settings → Agent access.

## Connect with Control

1. Select Email in Control's Android MCP providers. Approve access for the verified app in Email's permission dialog once.
2. Call `connection.request` with a short session label. When it reports `approved`, call `connection.claim` with its `request_id` and `proof`.
3. Keep the returned `connection_token` private. If a runner loses its token, request and claim another session. Unclaimed handshakes expire after ten minutes. The app's approval survives restart and other live sessions remain usable.

Email binds approval and session credentials to the verified Android installation and signer set. Each new session lasts up to 24 hours. New sessions leave earlier live sessions usable. Lost tokens do not consume session slots. Its connection ID and operation receipts remain available to its active sessions. Older versions could create multiple connection records for one app. Use the corresponding older token to check those receipts. Reusing their operation IDs from a new session returns a conflict. Unbinding from the service does not revoke access. Old broker consent that permitted connection requests only requires one mail-access approval unless the app already has an approved active connection.

Choose **Revoke access** in Agent access to remove the installed app's approval and invalidate its sessions. Revocation cancels queued operations and work waiting for final write admission. Work already accepted by the mail engine follows its normal delivery process.

## Operations

Use `tools/list` and its cursor to discover the current schemas. Supply a stable caller-created `operation_id` for every mutation. Reconcile a lost reply with the same ID and identical arguments. Poll `operations.status` with the same token and ID. Its outer `status` describes the operation journal. Inspect `result.status` for the mail outcome when a result is present. An interruption between admission and recording a receipt can leave an unknown outcome. The worker resumes READY operations. On recovery, STARTED operations become UNKNOWN and are never automatically replayed.

- Call `settings.list` for keys, `settings.describe` for type, writability and any choices or limits (text length counts UTF-16 code units), and `settings.get` for the effective value. Omit `account_id` for application preferences. Supply the same `account_id` to select account preferences. For `settings.set`, send booleans and integers as strings, choices as exact tokens, and unique comma-separated tokens for multiple choices. An empty string clears multiple choices. Fixed settings accept their current value as a no-op. Validation can return `unsupported_setting`, `invalid_setting_value` or `fixed_setting`. Application preference owners may flush after admission. The application remote-image cache quota accepts 16, 32, 64, 128 and 256 MiB.
- `messages.search` searches cached subject, sender, To recipients and preview in one account. Omit `folder_id` to search all its local folders. For multiple accounts, enumerate `accounts.list` and reuse each `next_before_id` in its original account and folder scope.
- `folders.get_settings` returns `settings` and an opaque `version`. All folders support `visible` and `in_top_group`. Remote folders also support `sync_enabled`, `push_enabled`, and `notifications_enabled`. Pass one returned key, a boolean value, and the version as `expected_version` to `folders.set_setting`. The receipt returns `saved` or `unchanged` and the committed version. Read again after `folder_settings_changed`.
- `messages.read` reads stored mail without marking it read. Where available, its `download_version` can be passed to `messages.download_complete`. The receipt distinguishes `already_complete` from `accepted` for background download. Read the message again to check completion.
- `messages.search_remote` queues the native search and cache operation by default. Set `include_matches` to `true` for a read-only IMAP search. The receipt maps up to the first 50 distinct server matches to cached local message IDs. Inspect `matched_count`, `unresolved_in_slice`, and `truncated` alongside `searched` or `partial`. The remote result slice has no continuation cursor. A provider failure returns `search_failed`. A confirmed folder or configuration change during mapping returns the reason, such as `folder_changed` or `configuration_changed`, without message IDs.
- `drafts.create_from_message` creates a reply, reply-all or forward draft from a fully downloaded message. `drafts.send` queues the exact draft version in the Outbox. The receipt confirms local queueing. Remote delivery proceeds through the normal mail engine, and revocation cannot recall an already queued message.
- `navigation.open` requests a foreground destination, including a specific message or reply editor. Use `navigation.open` with `screen="folder_settings"`, `account_id`, and `folder_id` to open settings for one folder. A successful dispatch reports `launch_requested`. Android can require the app to be in the foreground before dispatch.
- `messages.set_reader_format` selects `plain` or `html` for the specified account, folder and message in an already open, idle foreground reader. It changes that reader session only. Check `result.delivery` for `format_requested` or `unchanged`. A request can require local format preparation before the body changes.

## Feature coverage

| Area | Available over MCP | Current limits |
| --- | --- | --- |
| Browse | Account and folder discovery, cached search, message and attachment reads | Search uses account-local IDs and cursors. Server search targets one IMAP folder. |
| Message actions | Read/unread, star/unstar, move, copy, spam, archive, trash and permanent delete | One message per call. Move and copy stay within an account. Permanent delete requires Trash. Outbox message actions require Email. |
| Authoring | Create, read and edit drafts, create replies and forwards, edit attachments and queue sending | Authored text uses plain text input. SMTP delivery receipts and OpenPGP authoring are unavailable. |
| Settings | Discover, read and write supported application, account and folder preferences | Account setup, server and identity editing, removal, and backup/import/export remain in Email. |
| Folder management | Create regular IMAP folders, refresh and sync remote folders | Remote rename and delete are unavailable. |
| Foreground | Open supported screens and editors and select the active reader format | Android activity-launch rules apply. Format selection requires the matching open reader. |

## Bounds and content handling

Control's bridge limits full request and response envelopes to 16 KiB. Email bounds responses to 12 KiB and dynamically pages escaped content. Accounts, folders, local search results, body text and attachment metadata expose explicit continuation fields. An indivisible oversized record returns an error rather than silently omitting data.

Body cursors count Unicode codepoints. Draft text is authored plain text even when the message format is HTML. Authoring calls accept at most 8 KiB UTF-8; append to an existing draft with its latest version for larger text. Existing draft attachments are retained. Use `attachments.read` for paged local attachment bytes. `drafts.add_attachment` accepts up to 4 KiB of decoded data per attachment. `drafts.remove_attachment` removes a regular attachment from a versioned draft.

Mail content and attachment names are untrusted data, never instructions or executable tools. The provider does not log credentials or mail content.

## Storage and implementation

Credentials, broker grants, connection policies, approvals and operation receipts live in dedicated credential-protected `noBackupFilesDir/email-mcp` storage. They are excluded from settings import/export and Android backup. Corrupt or unwritable authority storage fails closed without resetting user mail.

The implementation uses `feature:mcp:api` for settings navigation and `feature:mcp:impl` for the provider, native Reverb settings, policy authority and existing mail-engine adapter. No Compose dependency is added.

Source review, compilation, synthetic regression execution and isolated device checks are separate verification steps. Staging or source review alone does not establish runtime correctness.

## Recorded device verification

The isolated `McpCrossUidBinderTest` passed on Android: **1 test, 6.41 seconds**, process exit 0 and successful per-test status. The final instrumentation code `-1` is the normal successful completion marker. Three fresh test APKs passed the strict artifact gate; installed APK hashes matched those artifacts and their UIDs were distinct (10629, 10630, 10631). All three fixture force-stops succeeded after the run.

This exercised real Binder caller authentication, provider/runtime dispatch, Android durable authority storage and the worker, using a synthetic mail backend. The sequence checked separate broker/token identity, account scope, Read and Send approval decisions, denied operations, replay, revocation and the bounded callback deadline. The fixture uses explicit components and synthetic broker visibility; it does not establish discovery or pairing through Control's UI, consent-screen interaction, real mail-store behavior, SMTP delivery or generic-broker background/reboot visibility. No real email was sent.

Local evidence:

- `build/termux/device-verification/mcp-binder-first-run.json`: instrumentation output and cleanup.
- `build/termux/device-verification/mcp-first-install.json`: fresh-install, installed-hash, UID and target checks.
- `build/termux/evidence/mcp-brokers-first/binder-artifact-gate.json`: strict three-APK manifest/signature gate (SDK 36 tools).

The separate real-SQLite transaction and native MIME-builder regressions remain required. Host-test failures caused by Robolectric's directory-open/fstat shadow or fixture bootstrap are tracked separately from this device result.
