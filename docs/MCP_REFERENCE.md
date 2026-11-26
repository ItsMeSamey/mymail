# Injector MCP reference review

Read through authenticated gh CLI from SmallThingz/Injector on 2026-11-22. No Injector checkout or source modification; no implementation source copied. The initial moving HEAD tree was 7027fd63f129ebb63dea42135f63c540fe38baf7. HEAD changed during the first reads, so those reads were not treated as one snapshot. All seven source paths were subsequently re-read with an explicit immutable ref: commit c6da1aa30f136c23593938768db3dc5420cdf489, tree ee9b626dc6cdad4d878fb77bdc87bdbbec9df4a7. Five files matched the earlier read byte-for-byte; ControlProvider.kt and StatusRpc.kt added replacement-plugin handling. Their pinned differences were read and the Binder, consent and receipt conclusions below rechecked. Per-file Git blob hashes are in mcp-reference-blobs.json. The pinned AndroidManifest.xml was also read.

Read files:
- AGENTS.md
- app/src/main/aidl/app/smallthingz/mcp/android/v1/IAndroidMcpProvider.aidl
- app/src/main/aidl/app/smallthingz/mcp/android/v1/IAndroidMcpCallback.aidl
- app/src/main/java/app/smallthingz/injector/ControlProvider.kt
- app/src/main/java/app/smallthingz/injector/ControlAccess.kt
- app/src/main/java/app/smallthingz/injector/ControlConsentActivity.kt
- app/src/main/java/app/smallthingz/injector/StatusRpc.kt

Relevant actual behavior:
- Same one-way Binder interfaces, method order and discovery action app.smallthingz.mcp.android.BIND_PROVIDER_V1 as Control's documented provider contract.
- Callback statuses 0 OK, 1 CONSENT_REQUIRED, 2 DENIED, 3 UNAVAILABLE.
- Binder caller UID captured before dispatch, then single installed package and current signer set resolved. Shared UID rejected, including hidden shared-package membership. Remote request metadata supplies no authority.
- Consent uses a private Activity target with immutable, one-shot PendingIntent. A nonce binds stored caller identity and a two-minute monotonic expiry. Local UI chooses READ or MANAGE; granting rechecks installed caller and persists before success.
- The consent UI uses shared NativePermissionDialog and a bottom sheet. It keeps scope in rotation state but ActivityResult does not itself confer authority.
- Grant checks, revocation and mutation admission share a synchronized access boundary. Response disclosure also rechecks the grant.
- Mutating tools require caller-local request_id. An operation fingerprint and UNKNOWN receipt persist before dispatch. Reusing a key for a different operation conflicts; ambiguous results remain queryable without repeating effects.
- MCP protocol version 2026-07-28; server/discover, tools/list and tools/call; resultType complete; TTL0/private capability caching.

Differences intentionally not copied into Email:
- Injector's local provider limit is 64 KiB. Actual Control Rust bridge envelopes have a 16 KiB limit, so Email's measured 12 KiB response budget and pagination remain required.
- Injector has READ/MANAGE app-level grants. Email originally had separate per-connection account scopes and Allow/Ask/Block decisions. The current app gives each authenticated connection full access to supported actions. See [Agent access](MCP.md).
- Injector stores integration grants/receipts in SharedPreferences. Email uses dedicated noBackup authority storage because its compatible settings backup must never carry grants or secrets.
- Injector's StatusRpc adds serverInfo _meta to result envelopes. Email follows the stricter actual Control bridge accepted tool-result fields.
- Injector accepts integer or string JSON-RPC IDs; actual Control requests use strings, matching Email's explicit bounded string-ID contract.

This review establishes source-level architecture comparison only. It does not claim Injector runtime security testing or Email interoperability validation.

## Package visibility evidence

The pinned Injector AndroidManifest.xml explicitly queries app.smallthingz.control. It also requests QUERY_ALL_PACKAGES for enabled-plugin inventory, an unrelated capability that Email does not need. Control's local manifest queries the provider discovery action app.smallthingz.mcp.android.BIND_PROVIDER_V1. Control checkout HEAD was 40c5b05a6fc08712ea9a866af3675a145237120a, manifest clean in git, SHA-256 c7fbe9fdf9e69b31c91aecf2cf3479fb865357b64bd8270c62a8ff22e989f5b4.

Email's MCP manifest exports only the bound provider and keeps both settings/consent activities private. It declares the two exact known application IDs documented below. Existing legacy UI queries concern contacts, attachments and OpenPGP, not Control.

Android's official automatically-visible package documentation states that an app binding to a service in this app becomes visible without an explicit queries declaration: https://developer.android.com/training/package-visibility/automatic (read 2026-11-22, page updated 2026-11-16). Therefore the initial authenticated Binder interaction has a documented automatic visibility path. The initial Binder path does not require broad package visibility. Explicit known-app declarations below make deferred known-app lookup independent of that initial binding visibility. Background/reboot package visibility behavior remains a runtime verification item; unresolved caller identity must fail closed, never bypass signer/current-install checks.

## Verified application IDs and caller lifetime

Control declares applicationId `app.smallthingz.control` in app/build.gradle.kts (clean checkout commit 40c5b05a6fc08712ea9a866af3675a145237120a, Git blob 0b26d97af617df11e4d0d684098d1116d3821ee7). Debug, release and conditional privateQa builds use that same ID; no applicationIdSuffix or product flavors are declared. Its namespace `dev.aicore.app` is not its application ID.

Injector declares applicationId `app.smallthingz.injector` in pinned app/build.gradle (blob 09d2f808b59fe6e6acca0f04d294df43a82f48d8); app and root Gradle declare no ID suffix or product flavors. Its reviewed MCP implementation is a provider, not evidence of an existing Email client.

Read-only PackageManager listing on 2026-11-22 confirmed exact installed packages app.smallthingz.control (UID 10382) and app.smallthingz.injector (UID 10383). Root-visible package metadata does not prove that Email can resolve either caller. Separately installed Control UIQA packages are test applications, not supported production variants.

The provider manifest explicitly queries these two verified IDs. This supports known-app package lookup during deferred work and local policy review without QUERY_ALL_PACKAGES. It grants no MCP access: AndroidCallerIdentityResolver still requires unlocked user storage, exactly one package for the Binder UID, matching package UID, no sharedUserId, enabled application, current signers and firstInstallTime. McpRuntime.resolveCaller compares the full current identity; principalCurrent additionally requires the broker grant. The policy engine uses that check at admission and final commit.

Generic brokers still use Android's automatic visibility from binding. Their background/reboot visibility is unverified; an unresolved or changed identity fails closed. No automatic-visibility or real Control/Injector interoperability claim is established by the synthetic Binder fixture: its test manifest explicitly queries its two fixture brokers. The fixture removes only the two production package queries. Its final allowed query list retains both synthetic brokers and the three observed AndroidX runner services: androidx.test.orchestrator, androidx.test.services and com.google.android.apps.common.testing.services. The artifact verifier requires that exact five-package host list, only the synthetic host for standalone brokers, and rejects production broker visibility or QUERY_ALL_PACKAGES.

No getAccess, requestConsent, pairing, grant, email operation, Control modification or reboot was performed for this evidence.
