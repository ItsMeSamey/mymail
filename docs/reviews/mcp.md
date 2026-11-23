# Independent MCP council review

Status: **whole implementation and runtime approval pending**. Earlier accepted source hashes below are historical checkpoints, not current integration clearance. Policy, scoped tool decoding, most native UI and MIME/transaction slices have received independent source review. No MCP build or synthetic test execution has yet been accepted by this council; no personal mailbox was exercised.

Current source disposition: no remaining concrete blocker was found in the reviewed frozen slices for guarded integration and compilation. The notification lock inversion, final human-readable approval targets, UNKNOWN acknowledgement and authority/DI wiring have source acceptance. The complete integrated build, focused synthetic executions, actual Binder/WorkManager behavior and isolated visual validation remain unverified.

## Inspected integration contract

Control checkout: `/data/data/com.termux/files/home/projects/control`; observed HEAD `40c5b05a6fc08712ea9a866af3675a145237120a`. The inspected working-tree files are identified separately because HEAD alone does not establish their contents:

| File | SHA-256 |
|---|---|
| docs/ANDROID_MCP.md | 48459a5226cff095d25ca834f130c0c404156f0215c98546941da6a1265e1bc5 |
| AndroidMcpProtocol.kt | 38bdb5362a759b7c8efb4332e253b9f02d44b8b65cac17f4b2fdbeb77513d6ab |
| AndroidMcpBinder.kt | 5a61a626612e1e2f5ae8ed0f35d680eb71aff2c8ee7aee8a29b972b11aef09e1 |
| AndroidMcpClient.kt | 1297f8bbb2074879b19656df21bfc2613e22b641a30270cc1c7a6c8b2124e33e |
| AndroidMcpState.kt | f8d670d449b466ba1aa1bb7240f2e426f848c6e5c1329ddf004e3a84b88597ac |

Kotlin paths above are relative to `app/src/main/java/dev/aicore/app/phone/mcp/`.

Control discovers an exported app-owned Binder service with action `app.smallthingz.mcp.android.BIND_PROVIDER_V1`. The exact AIDL package, method order and oneway declarations are part of interoperability. Provider consent, grants, account scope, revocation and per-call authority belong in Email. No separate network listener is required for this integration.

### MCP-01: distinguish authenticated callers from claimed agent identity

The Binder identity is the installed Android caller. Control's request metadata identifies Control and its version; it does not carry a separately authenticated upstream agent-session identity. Its route reference protects Control's own opt-in lifecycle and is not forwarded as a provider-authenticated remote-client identity.

Consequently, trusting an arbitrary tool argument or metadata label as an authenticated connection would let another caller behind the same Control app claim that connection. The Email owner proposes independent random connection capabilities, bound to the resolved caller UID/package/install/signing identity, with locally approved account scopes and capability policies. This is an acceptable design direction, not a review of implemented code. Connection labels remain display data. Secrets must not be enumerated, logged or exported with settings backups; remote tools cannot approve or widen grants.

### MCP-02: asynchronous approval must not outlive a Binder reply

`AndroidMcpBinder` waits five seconds per bind/reply. `tools/call` timeouts are reported as an unknown outcome; the client creates fresh JSON-RPC IDs for subsequent requests. A provider must not hold a synchronous tool callback open while waiting for human approval, and JSON-RPC IDs alone cannot make side effects idempotent.

Email's proposed ASK flow promptly returns a pending operation identifier. Local UI approves the exact immutable operation. Dispatch rechecks connection identity, grant revision, selected account scope and operation snapshot. A stable operation key/state must prevent duplicate send/delete dispatch after timeout or repeated polling. No tool may approve its own request. Existing uncertain delivery must not be silently retried.

### MCP-03: the bridge has a smaller payload limit than Binder

Although the Android profile accepts 65,536-byte UTF-8 envelopes, Control's `native/bridge/src/mcp_provider.rs` sets `MAX_JSON_BYTES = 16 * 1024` for serialized provider requests and results. This end-to-end limit includes JSON escaping and enclosing fields.

Catalogs, search results, bodies and attachment transfers must be byte-bounded/paginated. Duplicating the full message body into both text and structured content consumes the same limit twice. Draft/body writes exceeding the bound need explicit chunking or a clear rejection; silent truncation is unacceptable. The Rust bridge permits only `resultType`, `content`, `structuredContent` and `isError` at the tool-result object level.

## Focused implementation verification still required

Once the owner's staged API is available, review and test the actual implementation with a synthetic mailbox backend:

- Another caller/connection cannot use a captured pending request or operation identifier.
- Deny and account-scope boundaries are checked on direct tool calls, regardless of tool-list visibility.
- Grant revocation or a changed policy invalidates queued approval before side effects.
- Modified draft recipients/body/attachments cannot reuse prior send approval.
- Repeated operation keys, concurrent commits and ambiguous worker completion do not enqueue a second send.
- Process death and expired consent cannot revive a previously approved or stale pending action.
- Large and escape-heavy bodies/catalogs stay within measured end-to-end envelopes, with complete pagination and no silent content loss.

These were the initial acceptance cases, not passing-test claims. Subsequent source reviews and their current disposition are recorded below. No production or Gradle configuration was changed for this document.

## Mail-engine semantics identified during independent review

### MCP-04: draft approval must share the real mutation boundary

`MessagingController.deleteDraft` delegates to asynchronous generic message deletion; other UI routes can delete or move a draft without calling that wrapper. A mutex around the wrapper or inside the MCP backend would therefore leave a stale-fingerprint race against ordinary UI/background writers.

The owner is moving checks and writes into the actual mail-store transaction. Independent reading of `LockableDatabase.execute(true)` confirms that nested calls on the same instance/thread participate in the outer SQLite transaction; return occurs after `endTransaction`. Its reentrant read lock alone is not a write exclusion mechanism. The owner traced the message-store factory to the same cached LocalStore database; this identity chain and the final patch still require applied-source/test review.

The final live policy admission must happen after dispatcher/snapshot preparation, at the local write boundary. Terminal success must follow the outer transaction commit. The exact treatment of already admitted in-flight work versus later revocation must be explicit. `saveDraft` returning null after a caught error must abort/roll back the encompassing operation, not commit a partial mutation.

### MCP-05: stored draft MIME is not the final outgoing message

Independent source evidence:

- `MessageBuilder.java:336` includes quoted text in a saved draft even when the composer would hide it when sending.
- `MessageBuilder.java:356` applies the identity signature only for sending.
- `PgpMessageBuilder.java:193` encrypts drafts to the sender only.

Consequently, directly queueing a copy of arbitrary stored draft MIME can expose hidden quoted text, omit the intended signature, or produce an encrypted message recipients cannot read. The backend/codec owner independently identified the same distinction and is preparing final MIME through the real composer builder and validated draft metadata. Approval preview and fingerprint must represent that final outgoing message, including recipient groups and attachments.

Partial, missing-part or unsupported encrypted drafts must be rejected explicitly, without save or Outbox enqueue. This preserves the fork's existing complete-draft protection instead of bypassing MessageLoaderHelper through MCP. Rejection is not a claim of encrypted-draft sending support.

Required concrete regressions include a real hidden-quote draft converted to final MIME, signature exactly once, To/Cc/Bcc preservation, malformed/oversized metadata rejection, partial-source rejection, and concurrent normal-editor mutation before MCP commit. None has yet been executed or accepted by this reviewer.

### Follow-up source review: concrete corrections

The following issues were reproduced by inspecting staged source and reported to their owners. They are source findings, not claims of exercised Android behavior:

- A valid JSON-RPC request ID was lost on envelope/method errors, which makes Control reject the error response. The staged protocol now carries the parsed ID through validation exceptions.
- UTF-16 body offsets could split an emoji. The typed catalog and both backend read routes now use Unicode code-point offsets with validated input.
- A stale account special-folder pointer could allow MOVE to reach an actual TRASH/DRAFTS/ARCHIVE folder under the weaker modification capability. Both backend admission and the synchronous controller bridge now check actual folder types as well as configured pointers.
- Present draft metadata without a message format could silently take the external-draft fallback. The codec now rejects this metadata, preserves same-account original-message references, and explicitly rejects unsupported quoted-format conversion.
- The native input root bypasses ordinary View obscured-touch filtering. The UI reviewer required filtering before phase dispatch plus cancellation of retained pointer/key input on focus/lifecycle loss. The corrected UI remains under review.
- The policy reviewer found duplicate-send UNKNOWN quarantine needed at start/commit, not just submission, and cached READ results needed fresh authority checks after policy changes. Corrections and persistence failure tests remain under review.

The actual DefaultMessageStoreFactory was independently read: it gets LocalStoreProvider.getInstance(accountId), passes the same localStore.database into LegacyMailMessageStore, and wraps that store. This confirms the shared SQLite transaction path rather than a backend-only mutex.

Backend source reviewed at SHA256 67328bc3b67ff121691d4b7ad5e478b5dc9e91405365eeb312f8072f7a763756 and codec at 2b7cd6a5ee3528d59974e82d2c559126b2749b4a632727717f609e95c0313cc7. The codec uses the real native composer builder. Synthetic fixture source covers signature once, hidden quotes, decoded attachment preservation, same-account original references, privacy snapshot changes, partial/crypto refusal and malformed metadata. Backend tests distinguish mocked policy/source guards from real SQLite concurrency; a real transaction regression is still required.

Authorization storage was independently reviewed by the policy council child: a dedicated noBackupFilesDir/email-mcp policy journal, with master enable and grants outside ordinary settings descriptors. App backup is also disabled in the manifest. This keeps connection secrets/grants out of compatible settings import/export. Durability corrections and executed tests are still pending.

The local MIME snapshot ceiling is 32 MiB; it is not a measured safe peak heap size. The runtime owner was asked to bound concurrent heavy preparations because parsing and immutable snapshots make multiple copies. Unsupported encrypted drafts remain explicitly refused. No actual account, message, attachment, network delivery, or production grant was exercised by this council.

### Source checkpoint after follow-up corrections

The policy/storage reviewer accepted the corrected source (engine 12740c1084de7916c0813d84c56f903b03fbf12548ed10ad530bbb1fab575e68; durable file 8a1077ac7ac881a3afce39720318f883406efe3b951117607b6610605d8f52ad), including final UNKNOWN-send admission, revoked READ-result filtering and persistence bounds/directory sync. It inspected 29 policy tests, none executed. The typed tool reviewer accepted its 14 staged tests and corrected approval input source, also unexecuted.

The backend reviewer subsequently inspected MessagingControllerLocalTransactionTest: production controller and stores with native SQLite, a competing ordinary composer save, failed Outbox-state insertion rollback, nested save/queue rollback, and visibility from a second thread after return. These are meaningful transaction fixtures; they have not run. An ordinary asynchronous delete-worker race is not covered by that fixture. The backend-production manifest records the 10 reviewed production candidates; source changes remain staged.

No remaining concrete source blocker was found in these reviewed slices. Overall MCP acceptance still requires service/coordinator/manifest integration review and appropriate build/test evidence. This checkpoint does not authorize or claim real-mail execution.

### Reopened backend findings after the source checkpoint

The preceding backend acceptance was reopened during the deeper native action audit. The backend owner found a cold-cache deadlock: queueRemoteDelete called a synchronous wrapper that dispatches to IO while holding the SQLite transaction. Its staged correction uses the shared same-thread Outbox lookup during an active local transaction; regression remains pending.

Council investigated whether Spam could bypass Trash permissions, because DefaultLocalDeleteOperationDecider immediately deletes Spam and the core test stub always returns false. Exact bridge inspection confirmed an existing check refuses any immediate-delete source before calling delete(false). The initial bypass report was therefore withdrawn: no bypass was demonstrated. The owner is adding early preparation rejection, Spam-folder configuration binding and a true-decider regression. Cold-cache deadlock regression and final source checks remain pending.

### Backend follow-up source disposition

The cold-cache lookup correction was verified in controller e9d841c3c79f4a5ea55b729ec597eb6ae6ad52258bedb64d95daa4c8e07f4fd4. Updated real-controller fixture source constructs a real cold DefaultOutboxFolderManager and bounds TRASH/PERMANENT_DELETE completion; it also tests the existing Spam refusal with a true immediate-delete decider. Early Spam preparation rejection and configuration binding were verified in backend b7460e90b09fb8a19ea3fd8806a96c10a35be558d7475986dadd3135e3a848bc.

Codec facec9462233814495e6bb3b068ff3835f8ecf0caf07a63fb0fb9dbebaca5ce9 enforces the combined text-part UTF-8 ceiling before append, preventing aggregate growth before rejection. Additional narrow source fixes make pending-command insertion throw on failure and reject failed Outbox folder creation, preserving truthful transaction acknowledgments. The pending-command failure regression is being staged. No current concrete source blocker was found in these corrections; every fixture remains unexecuted and overall runtime integration review remains open.

### Reopened: native notification monitors versus SQLite

After the prior backend source checkpoint, council traced the actual notification collaborators that the first controller fixture mocked. NewMailNotificationController.removeNewMailNotifications and NotificationRepository.removeNotifications are synchronized. They persist notification changes through LegacyMailNotificationStore, using the same LocalStore.database. Ordinary notification updates therefore acquire notification monitors before SQLite; MCP delete held the outer SQLite transaction before requesting those monitors. A concurrent normal update can wait on SQLite while holding the monitor that MCP needs, creating a real lock inversion.

The correction owner is deferring notification removals and external listener/cache callbacks until successful outer commit, leaving ordinary nontransaction calls unchanged and discarding callbacks on rollback. LocalStore.notifyChange also synchronously invokes MessageListRepository listeners and needs the same boundary. New controller transactions must refuse an unrelated ambient SQLite transaction so callback delivery cannot precede an unknown outer commit.

Disposition: **resolved by source review; execution pending**. Controller e77b5db4fc2f6db958dbdbb4351b66cec9075642ec69126c362dc525bf62efdc and callback helper b792d588e9b14dac43eaaf782232854300d9b8bcad8f90d575cdacc4e869e37b defer external callbacks until the actual outer commit and discard them on rollback. The separate LocalStore notification patch covers the real synchronous repository observer. The 15-case real-controller fixture c32970c901b74e0a28e60bc7ce81fc3ecfaf47f06b6eb389e7f0d0d128db2b4a includes actual notification-monitor contention, callback delivery outside SQLite, rollback suppression, direct-queue commit ownership and ambient-transaction rejection. Source was independently read; none of these tests has run. This disposition supersedes earlier backend hashes for callback paths.

### Frozen source checkpoint for integration and compilation

No remaining concrete source blocker was found in the reviewed slices. This is permission to proceed through the already authorized guarded integration/build workflow, not a claim that MCP works on device. The runtime now binds live Android identity and broker permission into policy gates, delegates execution to the reviewed runner, bounds MIME work to one operation, recovers READY scheduling without replaying UNKNOWN, and publishes UI refresh events asynchronously so a blocked screen cannot consume a one-time connection-token reply.

The policy reviewer accepted engine bf532da33df42309b8e414a0e71ead61c3cbc389a2ff3f1ece3a96ddc4af3f1b and models c32bd827b07c2609312fbb845368a56cff2b7f06690bd21d8451c7dc3c0e877f. UNKNOWN acknowledgement preserves the uncertain receipt, cancels previously queued matching work and rejects old preparation grants; only a fresh explicit operation may proceed. Broker pruning retires old authority and preserves monotonic revision checks. Reviewed tests remain unexecuted: 36 policy, 8 broker and 14 runner.

The UI reviewer accepted final native settings/consent/recovery controls, immutable approval binding, human-readable account/folder/message targets, exact final-MIME recipients/body/attachment previews, lifecycle input cancellation and safe Forget behavior. Executor routing and encoded-byte pagination were reviewed separately; final fixtures cover scope, Unicode, escaping, body/attachment cursor progress and approval snapshot matching. Manifest inspection confirms the Binder provider is intentionally exported while settings/consent Activities are private. DI uses lazy runtime/controller bindings and the API-only settings navigation edge; explicit Moshi, Okio and Mime4j dependencies were added after review.

Outstanding evidence: integrated Kotlin/Java/AIDL/resource compilation; focused synthetic test execution including the real SQLite/monitor regression, cancelled-coroutine finalization and isolated UI input fixtures; actual Control connection/approval/revocation behavior against synthetic data; optimized size/performance measurement and visual acceptance. No personal mailbox or real send is permitted for this validation.

### Injector reference corroboration

Council independently read Injector AGENTS.md, both v1 AIDL interfaces, ControlAccess.kt and ControlProvider.kt through read-only gh API calls pinned to c6da1aa30f136c23593938768db3dc5420cdf489. This confirms the exact Binder method order/action/status codes, installed caller/signing-set checks, immutable one-shot nonce consent, synchronized final grant admission/disclosure, and persistent UNKNOWN operation receipt before mutation dispatch. Injector source was not modified or copied into production.

The full reference manifest is build/mcp-stage/server-tests/injector-reference-blobs.json, maintained by the protocol owner. Control's actual 16 KiB bridge envelope remains the stricter Email pagination constraint despite Injector's 64 KiB local Binder payload ceiling. Email intentionally adds per-connection account/action policy and dedicated no-backup grant storage. Source comparison does not establish live interoperability.

### Isolated cross-UID Binder fixture source review

Accepted for the coordinated test-source checkpoint: build/mcp-stage/binder-verification/manifest.json SHA256 516d220213b48abe1eabb211621daf98a0459ad192bdc7d4e16ab8d29b57c6a9 (14 files). Council independently verified staged hashes, UID10533 ownership, XML parsing and current target preimages; the Python verifier parsed successfully. No build, installation, data reset, instrumentation or device action was performed by this review.

The host is fixed to app.smallthings.email.mcp.tests with an empty account manager and exclusively synthetic backend; real provider/runtime/policy/worker code is exercised. Separate brokers app.smallthings.email.mcp.broker and .broker.other use fixed explicit components and require the exact same-signer host caller. Manifests remove discovery, browser/OAuth routes and network access. The artifact verifier checks actual merged manifests, fixed packages, private test application/instrumentation target, version0.1.0/code4, debug/test-only flags, absence of shared UID/network/discovery, matching verified signing certificates and unchanged APK bytes before the optional fixed-package install/reset/run. Personal Email and Control package IDs are not mutation targets.

Review corrected two concrete fixture defects: timeout verification now requires one backend entry and at least four seconds elapsed, preventing an immediate exception from passing as a deadline; cleanup now attempts all three fixed force-stops even if one subprocess fails, recording failures without replacing the instrumentation outcome. The source test also asserts foreign-UID token rejection, account scope, READ/SEND Ask with no early disclosure/effect, exact approval followed by the real worker receipt, idempotent send, revoked result disclosure and revocation.

Final reviewed test SHA256959bafb5b6669be87d4e74568ccdea4f8d626046c9ee532fc2440fda012b41be; verifier f32830b5ac6c3135938129586f95296b168545fa099cd5cdb488db658468995b; broker981729d26720caaf2fe9e12137aa54622250b30ca9daa9e4b8895f83bb7e7986. One bounded instrumentation sequence is prepared, none executed. Actual APK preflight and device execution remain required. This fixture does not prove SMTP/OAuth, real-store MIME behavior, production Control interoperability, approval UI/PendingIntent consumption, restart behavior or late duplicate callback handling.

### First compiler correction: helper resolution

Accepted compile-fix1 as an exact two-line correction, controller e77b5db4fc2f6db958dbdbb4351b66cec9075642ec69126c362dc525bf62efdc to ea9b948e2aae5311faf3f5865bdf256f1b894c1df6241345e1163dee2e01b909. The same-package Preconditions.requireNotNull returns Unit; explicitly calling kotlin.requireNotNull preserves null rejection and returns the real Long destination for the existing folder guards. The added OutboxFolderStorage import resolves the already reviewed same-thread lookup without changing the transaction branch. No fabricated ID, cast, permission or transaction change is introduced. Exact before/after bytes were independently verified. Recompilation remains pending.

### Second compiler correction: public directory-sync APIs

Accepted compile-fix2 helper4fe0242338a6f2c7a2d5e2ce21bfc7cb6995b82855c20ff73504ef34e2b1d4b4 and focused test5873e6bda98b22af8058f9b6339ff3426a2f307469e856a637c0bf7b16b3f9b8. Council independently inspected the configured Android37 SDK jar using javap: O_DIRECTORY is not public, while O_RDONLY/O_CLOEXEC, fstat, S_ISDIR, st_mode and fsync are available. The fix opens the descriptor, verifies that descriptor is a directory, performs the real directory fsync, and closes in finally. Existing creation/publication sync calls and fail-closed unavailable handling remain intact. No raw constant or skipped sync was introduced. The added regular-file rejection fixture is meaningful but unexecuted. Both current preimages and exact staged hashes were verified; recompilation/runtime durability remain pending.

### Focused fixture compilation correction

Accepted fixture-fix1 c32970c901b74e0a28e60bc7ce81fc3ecfaf47f06b6eb389e7f0d0d128db2b4a to02868b8bcb56cd4d1b7d46b43225081f62e7901a80c59357d8d5022bd62567e8. The single new transaction-test file qualifies ten value-returning kotlin.requireNotNull calls and constructs its unchanged To recipient through the actual MessageBuilder AddressHeaderBuilder/createHeaderValue plus setHeader API. Council reconstructed the exact candidate hash and inspected the production API. Assertions, addresses, body and production engine remain unchanged. This fixes fixture compilation; it is not a passing-test claim.

### Known-app visibility and isolated fixture projection

Accepted the final five-file package-visibility manifest34538c7e5d9be2e6535ef45aa33af2ee23ac236fd75eb351426fccecbf060736 for the builder-inactive checkpoint. Current target preimages, staged hashes, UID10533 ownership, XML and Python syntax were independently verified. Control applicationId app.smallthingz.control was confirmed from its pinned app Gradle/blob, and Injector app.smallthingz.injector from pinned gh source. Main manifestfcddcdcc8984a606a3d010f870c08ad3fb005b120a51153b7c4f4bcc7b639579 adds only those two exact queries; no grant, signer, UID, account or final-admission rule changes. Generic background/reboot visibility remains unverified and must fail closed.

Final fixture manifest0201ba6ac881ed8a380d4ae2f3c192d4573d62d40a5dc5336d747c3f7549c776 selectively removes those two production query nodes and unused CAMERA/POST_NOTIFICATIONS permissions. It preserves the existing two synthetic broker queries and three AndroidX runner queries. Council read actual merger blame mapping androidx.test.orchestrator, androidx.test.services and com.google.android.apps.common.testing.services to runner1.7.0. Earlier proposed whole-queries replacement/exact-two host checks were superseded before acceptance.

Verifier5063a119ae0f1f9e5a2e573b70d5ad1e018c69280b5df8a712f97ab819e7e05c requires the exact observed five-package host scope and one synthetic-host query for each standalone broker; it rejects production broker visibility, non-package/broad queries and the two unused permissions while retaining network/OAuth/package/signature/UID-isolation guards. The protocol owner reports ten mocked guard cases passed; that is synthetic validator evidence, not actual APK/signature/device verification. Regenerated merged manifests/APKs and the real artifact verifier are still required. No getAccess, pairing, approval grant, mail operation or device action was performed for this review.

### Unit fixture interface and test dependency correction

Accepted unit-compile-fix1 after verifying all three current preimages/candidates: runner test85c81bc836b87b6c685292b0ebebed411bae93c44bd9fcbca3e9ca84a6291975 adds only the required synthetic describeTarget method, checking authorized account and exact synthetic key; local controller test03654411b00a9a1ac9a371d3f0a8b092f01a2846d545dd93b8350c9a0cd52b2b wraps its unchanged sole address in MailIdentity at original index0. Existing assertions remain unchanged.

Build file120c829c13ccd87a8c4e2c634fac4b6d0a7221ecb2e5dfa32964594ce03b9cf2 adds only testImplementation(projects.feature.mail.message.composer.api). Council read that module's actual HtmlSignatureSanitizer interface and the unchanged real SimpleMessageBuilder fixture; legacy.core exposes the owner only as implementation, explaining the test compile failure. Production dependencies, builder behavior and sanitizer are unchanged. Test-source application follows the authorized failed-target checkpoint; the graph edit must wait until the active run ends. No build or test was executed by council for this review.


## Android SQLite controller fixture source review

The Robolectric native SQLite cases did not reach behavior on the Linux aarch64 build host. This is not passing transaction evidence. The proposed Android port preserves the real SQLite and controller tests rather than replacing their database with a mock.

Independent comparison of the accepted host fixture `02868b8bcb56cd4d1b7d46b43225081f62e7901a80c59357d8d5022bd62567e8` against staged Android fixture `424b9931b63bbe299298ebce25095dc25ff17b3242b4eec0c8b81c0375cc4857` found all 15 test bodies and assertions unchanged. The differences are runner/base-class annotations, per-test environment startup/cleanup, synthetic account/UID helper imports, and Android context selection. This retains the actual synchronized NewMailNotificationController monitor versus SQLite regression, ordinary composer save blocking, post-commit observer assertions, rollback suppression, failing SQLite insert triggers, cold Outbox cache cases, exact refusal errors, and negative transport assertions.

The staged environment `e1204e6ac093d8a95bad1393c0c91c5d3465a7bcd564f6b934324cc6beaad41b` retains production LocalStoreProvider, DefaultMessageStoreFactory, MessageStoreManager, DefaultMessageListRepository and SaveMessageDataCreator. The factory still passes the cached LocalStore database through its real notifier/listenable wrappers. The copied UID helper still returns FAKE; the account helper uses example.test addresses without credentials and keeps profile IDs consistent. No production API or assertion is weakened by these reviewed source adaptations.

Mockito's pinned [v5.24.0 Android documentation](https://github.com/mockito/mockito/blob/v5.24.0/mockito-core/src/main/java/org/mockito/Mockito.java#L153-L166) independently confirms that mockito-android uses Dexmaker inline for final classes/methods, requires Android API 28 or newer and extractNativeLibs=true. This supports the proposed dependency choice; it does not prove device compatibility. The final dependency/manifest and final-mock/spy preflight have not yet been reviewed by this council lane.

Disposition: the controller test migration above is source-accepted for the coordinated test build, subject to final manifest/hash consistency. council_data_auth owns the independent complete APK/data isolation review. No Android fixture build, install, preflight or SQLite test execution is claimed here. Source review is not clearance to use the personal Email installation or its data.


## Focused test fixture runtime corrections

Independent review accepts two test-only fixes at the inactive failed-target checkpoint: LegacyMailBackendTest `9fbd9c771082cf6c2de131a20bb9a44f1e98b20ff1362fdf15b9fd2fc67e02b1` to `b0d4994784bfdf95f5e689a98c355cd7e03f291488f44b1ec5e635fc9040bf28`, and MailMimeCodecTest `c511b409a968b4164a38a7b79ee4fe56e79c057b8bf820aceea89379fde0bf7e` to `2418c92661a7fff6ffccc2b73b4fe7d390173acc46db1e2508c8468b27295d0e`. Current preimages and staged hashes were verified. The backend candidate reconstructs from exactly two explicit Unit return annotations; the actual JUnit InvalidTestClassError names those two non-void methods. The codec candidate initializes the existing TestLogger before each case and resets it afterward. Test assertions, production parsing, and dependency graph are unchanged. Four codec failures explicitly identify an uninitialized logger; three sanitized metadata failures may share that cause but require the rerun to establish it. Acceptance is not a passing test result.

## Android SQLite final preflight source disposition

Final staged manifest `fac70b2ba822edeaf2dad73df87b24035f44fb207d1992009bad75e09911d332` and all 12 candidate/preimage hashes were independently verified. The earlier 15-case controller parity and real-store graph acceptance remains unchanged. AndroidFinalMockingPreflightTest `d561ab4654d841d2e22ced8330a8314585d1c0852ae2a116ef68a53d7c1595d2` actually mocks and verifies a final Kotlin class, then spies its real and stubbed calls. It verifies API 28+, extracted native libraries and the plain self-target fixture application before the database suite. The Android test graph pins Mockito Android 5.24.0 and the existing Kotlin bridge 6.4.0, excluding only the bridge's direct mockito-core edge so the Android artifact supplies its mock-maker graph. No JVM mock-maker override, mocked database substitute or assertion bypass is introduced. Source accepted for root's coordinated graph/build checkpoint; council_data_auth owns the separate full APK/data isolation verdict. The preflight and 30 real SQLite cases are still unexecuted at this review.

## Isolated cross-UID Binder device result

Council independently read `build/termux/device-verification/mcp-binder-first-run.json`, SHA256 `d86bbc11aad0fca5c16cb8a36b351a5726ddd8866e023dc73049bbe838f9e145`, and `mcp-first-install.json`, SHA256 `b5e2df11efa2994b8fcffbec783a67a6d6a5f8539a2748898fce8703e8665542`. The instrumentation output reports `OK (1 test)`, 6.41 seconds and shell exit 0 for McpCrossUidBinderTest. The receipt records successful cleanup of all three fixed fixture packages. The install receipt records previously absent isolated packages, exact installed-base hashes matching the gated artifacts, distinct UIDs 10629/10630/10631, self-target instrumentation and no fixture provider discovery.

This is actual runtime evidence for the bounded synthetic cross-UID provider/runtime/policy/worker sequence and Android durable storage, including the previously reviewed approval, token-binding, revocation and timeout assertions. It uses the synthetic mail backend; it does not establish real mail-store/SMTP behavior, actual Control pairing UI, OAuth correctness, pixel parity, or restart/power-loss durability. Council only read these receipts and did not initiate device actions.


## Host directory persistence test adapter

Delegated independent review by council_mcp/policy_state_review accepts test-only HostDirectoryOsShadow `e3b93e30b8c342a74ddab9e2a847cb5c73e45ba96ab10f0c737706b680083b34`. It bridges Robolectric's incomplete directory descriptor behavior using a real host FileChannel opened READ, actual Unix mode, force(true), strict descriptor ownership, and real close. The reviewer checked the installed JDK path from force through implForce to FileDispatcher.force; this is not a successful no-op fsync. Injected sync failures throw and preserve the repository fail-closed latch. All nine existing DurableJsonFile assertions remain, with additional sync-failure and successful-sync/descriptor-leak checks. AtomicPolicyRepositoryTest and DefaultMcpUiControllerTest only opt into the test shadow. No production durability code is changed.

Accepted test hashes: AtomicPolicyRepositoryTest `b0e5ce1c0508d872ed923ccf6380dafbc2ac59cd5b0395bf89cb2c75bbf96502`; DurableJsonFileTest `20f90a933ab2572b6d9b94d2aeaa2c5e5d522f550ed1426267d40bc757ecd1ca`; DefaultMcpUiControllerTest `1a1385206c4f7cc88aa950fd123d98953d4306b51723a1bf25f27fd6bb47c770`. Stage manifests: persistence-test-fix/source-map.json `d2b4594c9317697729540e8e5882feb236a0936b0a444f12a8e7085f6bd87f42`, controller-persistence-test-fix/manifest.json `1e3a664ffa2909e0fa467e845fffcd355c2babb38a4b509f71296c26cecfb968`, both beneath build/mcp-stage. Review covers source correctness, not a rerun result or simulated power-loss proof. Actual Android persistence evidence remains the separate isolated Binder run above.


## Android test packaging and logger dependency correction

Accepted exact test-only three-file stage `build/mcp-stage/sqlite-packaging-fix1/manifest.json`, SHA256 `6ae426f64ee794309068eddeb035c0761eedf45adaf983c45680a9daee63ff7d`, after verifying every current preimage and candidate hash. AGP rejected the manually declared extractNativeLibs attribute. The replacement configures useLegacyPackaging=true only on the debug variant's AndroidTest packaging component and removes that source manifest attribute. The actual device preflight still requires FLAG_EXTRACT_NATIVE_LIBS; it is not bypassed. Council independently ran javap on the installed AGP 9.5.1 API jar, confirming the public LibraryVariant/HasAndroidTest to AndroidTest/GeneratesTestApk/GeneratesApk to ApkPackaging/JniLibsApkPackaging Boolean property chain. Owner's saved API output is `agp-api-javap.txt` in the same stage. The separate MCP graph line adds only testImplementation(projects.legacy.logging), the actual module owning the fixture's Log facade. No production source, production packaging, assertion or permission changes are included.

Accepted after hashes: legacy/core build script `e07638dca5673927403c1741e796c38ce82364bb47db6fb098dc74379cea4a86`; isolated Android test manifest `fbf751e73497cf4549f4db01e304da472abd822f27d96261e6ae2ef5f11d2f97`; MCP test dependency script `d59e502181a4fd10908402e10f7b4fe59dea92f4e105bcd70666c6d1750d9ddf`. This releases source for the authorized idle build checkpoint. The rebuilt APK's generated extraction flag and runtime preflight remain verification requirements, not established results.

## Isolated visual adapter source review

Delegated council_mcp/tool_contract_review accepted visual adapter manifest `adff554bd9f7c86750c2a0d0321b9fe2e05b2c8edc0d58e0f26878072dfedf5c` after reading all four files, fixture application/manifest/build configuration and actual renderer/ViewModel wiring, and checking all ten source guards. Capture uses PixelCopy on the retained fixture Window only, with package, UID, lifecycle, focus and configuration checks. The real form/review renderers receive a synthetic controller that rejects/counts mutations; synthetic backend read/write counts and dedicated policy hashes are checked before/after. Cleanup restores owned callbacks, closes views/ViewModel/dialog, removes failed image/metadata artifacts and safely retires late callback bitmaps. No source blocker remained. This acceptance permits coordinated isolated compilation/capture; it is not evidence of successful capture, visual inspection or pixel parity. Any generated images remain unreviewed until separately inspected.


## Actual Android SQLite controller verification

Council independently read the isolated install, preflight and suite receipts and raw instrumentation logs under `build/termux/device-verification`. Installed APK `fb70b5dbc605b02cd5548b4e54a2293709179ce20d7750b4decdb7e56c1547a5` matched its gated artifact at isolated package app.smallthings.email.sqlite.tests, UID 10636. The install receipt SHA256 is `fdf8114fea7289e0f1a4eca24a2cadb9c2f90534ddf4fbf9594801487adf9a18`. The real final-mock/spy preflight output reports OK (1 test), 2.118 seconds, establishing actual Android framework compatibility and the unchanged isolation/native-library assertions on this device.

Suite receipt `sqlite-tests-first-run.json`, SHA256 `c5b5c58e222b5f4261725e448af1ec16e735fac80bdf9337636ee77f18ca3a0e`, correctly records failure despite shell exit 0. Its raw output SHA256 is `67f265dc2acf3bc676855719d2a906bc021b2b0934f41da08bc866f328e8457a`. Council parsed the instrumentation completion statuses and independently matched all 30 unique method names exactly once against the three actual Android source classes. Results: controller 15/15 passed, preferences 8/8 passed, schema 6/7 passed; overall 29/30, not a successful full suite. Instrumentation duration was 8.95 seconds and isolated-package cleanup exited 0.

The controller result is actual bounded runtime evidence for the previously reviewed real-store ordinary-editor exclusion, actual notification-monitor/SQLite contention, post-commit observers and rollback suppression, native Outbox queue commit visibility, failed durable insert rollbacks, cold-cache Trash/permanent-delete paths, and exact action refusal assertions. It uses real Android SQLite and production controller/store code with synthetic messages and mocked transport. It does not establish SMTP delivery, personal-account behavior, exhaustive race coverage or power-loss behavior.

The one schema failure is `folderDeletionRemovesRelatedMessageContentAndQueueState`: Android rejects the fixture's message_parts INSERT because mandatory seq is omitted. Council read the exact source at the reported line 128; the failure precedes DELETE and every deletion assertion. Those deletion semantics remain unverified until the owner supplies a valid fixture seed and the targeted rerun passes. No production storage change or assertion weakening is justified by this fixture failure. Council only reviewed existing evidence and performed no device actions.

## Local light-theme visual fixture correction

Delegated tool_contract_review accepted narrow visual-light source manifest `17dba676cef1567fda371eb63a3e7d242130f1affcef3925b559121c1790349a` after verifying both file hashes and eight guards. The private test Activity supplies a local night-mode configuration before resources/native owner construction; the original light assertion remains, with repeated local uiMode checks and versioned fixture metadata. Production/global/persisted theme state, capture boundaries, privacy checks and input safeguards remain unchanged. This is source acceptance only; the capture retry and visual review are separate evidence.

## SQLite evidence closure after the corrected fixture rerun

An independent backend audit verified the root's corrected install, preflight and single-method receipts, their raw output hashes, exact method names, and the preserved first-run evidence. The updated isolated APK is `5da81ceb6b88a3c8f7aef7a611967a933b74287c7e8e6ffff9faa3df485c6a64`; package UID remains 10636 and the update receipt records preserved data. The real final-mock/spy preflight passed again. `StoreSchemaDefinitionTest#folderDeletionRemovesRelatedMessageContentAndQueueState` then passed with its original deletion assertions after the synthetic root-part INSERT supplied required `seq=0`. Both host and Android fixture diffs contain only that seed correction.

The first run remains a recorded 29/30 failure. Combining its unchanged 29 successful cases with the corrected method gives passing Android evidence for all 30 unique cases: 15 controller, 7 schema and 8 preferences. This is evidence across two runs, not a fresh successful full-suite run on the updated APK. No unchanged case was rerun. The audit matched the complete method set, checked unchanged controller/preferences sources and the exact schema-only seed delta, and confirmed successful isolated-package cleanup.

The machine-readable [SQLite closure record](../verification/sqlite-android-closure.json) binds both APKs, source fingerprints, receipts, logs and fixture hashes. Original failed evidence remains intact. This closes the tested deletion semantics and previously pending SQLite fixtures; it does not establish SMTP delivery, personal-mailbox behavior, exhaustive race coverage or power-loss durability. This follow-up used existing artifacts only and performed no device actions.
