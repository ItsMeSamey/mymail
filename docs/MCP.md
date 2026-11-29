# Agent access

Email provides the SmallThingz Android MCP v1 Binder service used by Control. Agent access is always enabled. Manage connected applications in Settings → Agent access.

## Connect with Control

1. Select Email in Control's Android MCP providers and approve the broker request in Email.
2. Call `connection.request` with a short label and approve the connection in Email.
3. Call `connection.claim` with the returned `request_id` and `proof`. Keep the one-time `connection_token` private. If it is lost, revoke the connection and pair again.

Email verifies the broker's Android identity and requires the connection token for mail calls. Each approved connection has access to all supported actions across configured accounts. Revoking a connection prevents future admission. Work already accepted by the mail engine follows its normal delivery process.

## Operations

Use `tools/list` and its cursor to discover the current schemas. Supply a stable caller-created `operation_id` for every mutation. Reconcile a lost reply with the same ID and identical arguments. Poll `operations.status` with the same token and ID. Its outer `status` describes the operation journal. Inspect `result.status` for the mail outcome when a result is present. An interruption between admission and recording a receipt can leave an unknown outcome. The worker resumes READY operations. On recovery, STARTED operations become UNKNOWN and are never automatically replayed.

- `settings.list`, `settings.get`, and `settings.set` expose supported application and account preferences. A setting write reports acceptance by its owner.
- `folders.get_settings` returns `settings` and an opaque `version`. All folders support `visible` and `in_top_group`. Remote folders also support `sync_enabled`, `push_enabled`, and `notifications_enabled`. Pass one returned key, a boolean value, and the version as `expected_version` to `folders.set_setting`. The receipt returns `saved` or `unchanged` and the committed version. Read again after `folder_settings_changed`.
- `messages.read` reads stored mail without marking it read. Where available, its `download_version` can be passed to `messages.download_complete`. The receipt distinguishes `already_complete` from `accepted` for background download. Read the message again to check completion.
- `messages.search_remote` queues the native search and cache operation by default. Set `include_matches` to `true` for a read-only IMAP search. The receipt maps up to the first 50 distinct server matches to cached local message IDs. Inspect `matched_count`, `unresolved_in_slice`, and `truncated` alongside `searched` or `partial`. The remote result slice has no continuation cursor. A provider failure returns `search_failed`. A confirmed folder or configuration change during mapping returns the reason, such as `folder_changed` or `configuration_changed`, without message IDs.
- `drafts.create_from_message` creates a reply, reply-all or forward draft from a fully downloaded message. `drafts.send` queues the exact draft version in the Outbox. The receipt confirms local queueing. Remote delivery proceeds through the normal mail engine, and revocation cannot recall an already queued message.
- `navigation.open` requests a foreground destination, including a specific message or reply editor. Use `navigation.open` with `screen="folder_settings"`, `account_id`, and `folder_id` to open settings for one folder. A successful dispatch reports `launch_requested`. Android can require the app to be in the foreground before dispatch.
- `messages.set_reader_format` selects `plain` or `html` for the specified account, folder and message in an already open, idle foreground reader. It changes that reader session only. Check `result.delivery` for `format_requested` or `unchanged`. A request can require local format preparation before the body changes.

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
