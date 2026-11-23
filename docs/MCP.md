# Agent access

Email provides the SmallThingz Android MCP v1 Binder service used by Control. It does not open a network listener. Enable and manage it in Settings → Agent access.

An installed broker app first requests local consent. That grant only permits connection requests. Each agent connection then requests its own account scope and Allow / Ask / Block policies. The provider authenticates the broker's Android UID, package, installation and signing certificates; connection labels and MCP metadata are not credentials.

The connection claim returns a random capability once. Keep it private. If that reply is lost, revoke the request/connection locally and pair again; there is no token recovery or enumeration API. The underlying v1 broker protocol does not supply an authenticated upstream agent-session identity, so independent agent sessions must use separately approved connection capabilities.

On Android versions where the broker cannot launch provider consent, open Email → Settings → Agent access and approve the pending broker there. Consent and operation approval activities are private to Email.

## Connect with Control

Email implements the same provider contract used by Injector. Control discovers the installed Email provider.

1. Select Email in Control's Android MCP providers, then approve the broker request in Email → Settings → Agent access.
2. The agent calls `connection.request` with a short `label`. In Email, choose its accounts and action permissions, then approve.
3. The agent calls `connection.claim` with the returned `request_id` and `proof`, and retains the one-time `connection_token` for mail calls.
4. For Ask operations, review the pending request in Agent access. The agent checks `operations.status` with the same connection token and client-created operation ID.

Revocation is available in Agent access. Uncertain results require an explicit local acknowledgment before a fresh attempt; acknowledging never sends or replays an old operation.

## Permissions

| Capability | Operations |
|---|---|
| Read | Accounts, folders, search, stored message and authored draft text |
| Draft | Create and edit drafts |
| Edit | Read/starred flags, ordinary folder moves, archive |
| Trash | Move messages to Trash |
| Delete permanently | Permanent deletion |
| Send | Queue an exact draft version in the existing Outbox |

Allow executes within the approved scope. Ask creates a pending local decision. Block prevents the operation. Missing permissions are blocked. Global pause and broker/connection revocation block pending MCP operations before their final local commit. Mail already committed to the Outbox follows normal delivery; revocation does not unsend it. Changing a connection's policy invalidates outstanding approvals.

Read operations use locally stored mail and do not implicitly download messages or mark them read. Partially downloaded messages are identified explicitly; draft editing/sending requires complete source. Editing received mail means flags or location, not rewriting received message bodies.

## Operation and delivery contract

Every mutation needs a stable caller-created `operation_id`. Retry only with the same ID and identical arguments, then inspect `operations.status`. Ask-mode reads also require an operation ID. A timeout is not proof of failure.

An approved mutation is bound to its connection, account scope, final semantic payload and source version. Send review includes From, To, Cc, Bcc, subject, final body and attachment details. Draft content is converted with the app's native composer semantics, including quote visibility and signatures. Unsupported encrypted or unsafe legacy draft metadata fails explicitly.

A successful send operation returns a durable **queued** Outbox receipt. It does not claim remote delivery. The original draft is retained. Network delivery continues through the normal mail engine.

The policy journal persists an attempted-operation marker before the local mail commit. The stores are separate, so a crash between mail commit and receipt can leave an unknown outcome. Unknown operations are not automatically retried; same-semantic mutations across other connection keys are quarantined until locally resolved. WorkManager only resumes READY operations; replayed STARTED operations recover as UNKNOWN. Failed enqueue attempts are reconciled on subsequent provider/settings use.

## Bounds and content handling

Control's bridge limits full request and response envelopes to 16 KiB. Email bounds responses to 12 KiB and dynamically pages escaped content. Accounts, folders, search results, body text and attachment metadata expose explicit continuation fields. An indivisible oversized record returns an error rather than silently omitting data.

Body cursors count Unicode codepoints. Draft text is authored plain text even when the message format is HTML. Authoring calls accept at most 8 KiB UTF-8; append to an existing draft with its latest version for larger text. Existing draft attachments are retained; attachment upload is not provided.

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
