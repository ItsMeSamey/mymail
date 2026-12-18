package app.smallthings.email.feature.mcp.storage

import app.smallthings.email.feature.mcp.policy.CallerIdentity
import app.smallthings.email.feature.mcp.policy.McpPolicyEngine

/** Caller holds the policy fence. A legacy transport-only grant is insufficient without its mail approval. */
internal fun McpPolicyEngine.legacyAwareHistory(brokers: BrokerAccessStore, caller: CallerIdentity): BrokerWireHistory {
    val state = brokers.history(caller)
    return if (state.issued == 0L && brokers.allowed(caller) && hasSessionApproval(caller)) {
        brokers.adoptLegacyApproval(caller)
    } else state
}

/** Caller holds the policy revocation fence through the broker denial and these two durable commits. */
internal fun McpPolicyEngine.retireBrokerSessions(brokers: BrokerAccessStore, caller: CallerIdentity) {
    revokeCallerLocally(caller)
    val marker = brokers.history(caller).cleanupPendingFor
    if (marker != 0L) brokers.finishCleanup(caller, marker)
}
