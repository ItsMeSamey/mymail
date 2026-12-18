package app.smallthings.email.feature.mcp.ui

import kotlinx.coroutines.flow.StateFlow

/** UI-only models. No connection credential or caller-supplied authorization enters this boundary. */
internal enum class McpUiCapability { READ, DRAFT_WRITE, MESSAGE_MODIFY, TRASH, PERMANENT_DELETE, SEND, APPLICATION }
internal enum class McpUiDecision { ALLOW, ASK, DENY }
internal enum class McpUiOutcome { APPLIED, STALE, DENIED, UNAVAILABLE }
internal enum class McpUiOperationKind { SYNC_ACCOUNT, READ, EDIT_FOLDER_SETTINGS, CREATE_FOLDER, CREATE_DRAFT, UPDATE_DRAFT, EDIT_MESSAGES, MOVE, ARCHIVE, TRASH, PERMANENT_DELETE, SEND }

internal data class McpUiAccount(val id: String, val title: String, val detail: String?)
internal data class McpUiBroker(val label: String, val packageName: String)
internal data class McpUiAvailableBroker(val selector: String, val broker: McpUiBroker, val expiresAtMillis: Long)
internal data class McpUiBrokerGrant(val id: String, val revision: Long, val broker: McpUiBroker)
internal data class McpUiSavedPairing(val grant: McpUiBrokerGrant, val available: McpUiAvailableBroker?)
internal data class McpUiPolicy(
    val accountIds: Set<String>,
    val permissions: Map<McpUiCapability, McpUiDecision>,
) {
    fun decision(capability: McpUiCapability): McpUiDecision = permissions[capability] ?: McpUiDecision.DENY
}

internal data class McpUiConnection(
    val id: String,
    val revision: Long,
    val name: String,
    val broker: McpUiBroker,
    val policy: McpUiPolicy,
    val enabled: Boolean,
    val revoked: Boolean = false,
    /** Presentation-only link to this installation's current approved grant. */
    val brokerGrantId: String? = null,
)
internal data class McpUiConnectionRequest(
    val id: String,
    val revision: Long,
    val suggestedName: String,
    val broker: McpUiBroker,
    val expiresAtMillis: Long,
)
internal data class McpUiOperationRequest(
    val id: String,
    val revision: Long,
    val connectionName: String,
    val accountName: String,
    val kind: McpUiOperationKind,
    val subject: String?,
    val expiresAtMillis: Long,
)
/** Metadata for a quarantined uncertain mutation; never contains a replayable command. */
internal data class McpUiRecoveryRequest(
    val id: String,
    val revision: Long,
    val fingerprint: String,
    val connectionName: String,
    val capability: McpUiCapability,
    val createdAtMillis: Long,
    val clientOperationId: String,
)
internal data class McpUiSnapshot(
    val accounts: List<McpUiAccount> = emptyList(),
    val connections: List<McpUiConnection> = emptyList(),
    val connectionRequests: List<McpUiConnectionRequest> = emptyList(),
    val operationRequests: List<McpUiOperationRequest> = emptyList(),
    val available: Boolean = true,
    val enabled: Boolean = false,
    val revision: Long = 0,
    val brokers: List<McpUiBrokerGrant> = emptyList(),
    val pendingBrokers: List<McpUiBrokerConsent> = emptyList(),
    val recoveryRequests: List<McpUiRecoveryRequest> = emptyList(),
    val availableBrokers: List<McpUiAvailableBroker> = emptyList(),
    val savedPairings: List<McpUiSavedPairing> = emptyList(),
)
internal data class McpUiAttachment(val name: String, val sizeBytes: Long, val digest: String?)
internal data class McpUiBodyPage(
    val text: String,
    val previousCursor: String?,
    val nextCursor: String?,
)
/** All fields originate from one immutable backend snapshot; body paging stays bound to its fingerprint. */
internal data class McpUiOperationReview(
    val request: McpUiOperationRequest,
    val fingerprint: String,
    val from: List<String> = emptyList(),
    val to: List<String> = emptyList(),
    val cc: List<String> = emptyList(),
    val bcc: List<String> = emptyList(),
    val subject: String? = null,
    val targetDescriptions: List<String> = emptyList(),
    val attachments: List<McpUiAttachment> = emptyList(),
    val body: McpUiBodyPage? = null,
)
internal data class McpUiBrokerConsent(
    val nonce: String,
    val broker: McpUiBroker,
    val expiresAtMillis: Long,
)

/** Implemented by the provider coordinator. Every mutation revalidates authority and revision. */
internal interface McpUiController {
    val snapshots: StateFlow<McpUiSnapshot>
    suspend fun refresh()
    suspend fun setEnabled(enabled: Boolean, expectedRevision: Long): McpUiOutcome
    suspend fun revokeBroker(id: String, expectedRevision: Long): McpUiOutcome
    suspend fun saveConnection(id: String, expectedRevision: Long, name: String, policy: McpUiPolicy): McpUiOutcome
    suspend fun revokeConnection(id: String, expectedRevision: Long): McpUiOutcome
    suspend fun forgetConnection(id: String, expectedRevision: Long): McpUiOutcome
    suspend fun allowNewAttempt(id: String, expectedRevision: Long, expectedFingerprint: String): McpUiOutcome
    suspend fun approveConnection(id: String, expectedRevision: Long, name: String, policy: McpUiPolicy): McpUiOutcome
    suspend fun denyConnection(id: String, expectedRevision: Long): McpUiOutcome
    suspend fun operationReview(id: String, expectedRevision: Long): McpUiOperationReview?
    suspend fun operationBodyPage(id: String, expectedRevision: Long, fingerprint: String, cursor: String): McpUiBodyPage?
    suspend fun approveOperation(id: String, expectedRevision: Long, fingerprint: String): McpUiOutcome
    suspend fun denyOperation(id: String, expectedRevision: Long): McpUiOutcome
    suspend fun beginBrokerReview(selector: String): McpUiBrokerConsent? = null
    suspend fun brokerConsent(nonce: String): McpUiBrokerConsent?
    suspend fun approveBroker(nonce: String): McpUiOutcome
    suspend fun denyBroker(nonce: String): McpUiOutcome
}
