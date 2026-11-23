# MCP UI integration

Stage contents map directly to feature/mcp/api and feature/mcp/impl. No production graph edits are included.

- API namespace: app.smallthings.email.feature.mcp.api. Register McpSettingsNavigation as a singleton DefaultMcpSettingsNavigation, even when agent access is paused.
- Implementation namespace: app.smallthings.email.feature.mcp.impl. Register the provider coordinator's McpUiController singleton before opening settings.
- Private Activities: app.smallthings.email.feature.mcp.ui.McpSettingsActivity and app.smallthings.email.feature.mcp.ui.McpConsentActivity; exported=false. Consent uses standard launch mode and exact extra app.smallthings.email.feature.mcp.BROKER_NONCE. An Activity result never grants provider authority.
- Dependencies: MCP API, core UI theme API, legacy UI base, pinned native UI, AndroidX activity/core/lifecycle ViewModel/runtime, Koin Android. Apply shared ReverbUiEnvironment and the reviewed theme-input-cancel/ReverbSegmentedTouchTarget stage first; McpNativeStyle requires its public cancelInput().
- UI controller must publish immutable snapshots with bounded metadata; operation body pages are at most 8 KiB and remain bound to the immutable fingerprint. Every approval, policy save and revoke is revalidated by the controller, including the final backend commit permit.
- Nine JVM regressions use JUnit4 and kotlinx-coroutines-test. Instrumentation input fixtures require isolated test packaging; see ../APPROVAL_REVIEW.md relative to this stage root's parent.

Static XML/resource/UID checks passed. Compilation, synthetic tests and rendered light/dark/large-font/RTL/keyboard/system-inset checks remain for the centralized build. No real mail operation was performed.

Independent council source review accepted the main UI and resolved retained input findings. This is source acceptance only; the central build and isolated input/render checks remain pending.

Pending broker tickets are listed in Agent access for Control fallback. SettingsActivity remains private; the parent must supply a valid external fallback navigation route or provider-owned PendingIntent. No exported surface was added by this stage.

Recovery delta: unresolved UNKNOWN rows show metadata only and acknowledge an exact id/revision/fingerprint. Acknowledgement must invalidate pre-existing matching READY/STARTED-uncommitted attempts in the engine and never replay the old key. Revoked connections remain visible; their editor is read-only and Forget calls the guarded local delete path. No mail action or automatic journal pruning is performed by these UI paths. Independent council accepted Recovery/Forget source; compilation and runtime verification remain pending.
