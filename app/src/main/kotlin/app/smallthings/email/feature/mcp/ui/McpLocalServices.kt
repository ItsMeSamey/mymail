package app.smallthings.email.feature.mcp.ui

import app.smallthings.email.feature.mcp.android.AndroidCallerIdentity
import app.smallthings.email.feature.mcp.backend.MailAccount
import app.smallthings.email.feature.mcp.policy.CallerIdentity
import app.smallthings.email.feature.mcp.policy.McpPolicyEngine
import app.smallthings.email.feature.mcp.policy.OperationRecord
import app.smallthings.email.feature.mcp.storage.BrokerAccessStore

/** Trusted in-process UI boundary. None of these methods is an MCP tool. */
internal interface McpLocalServices {
    suspend fun engine(): McpPolicyEngine
    val brokers: BrokerAccessStore
    suspend fun localAccounts(): List<MailAccount>

    /** Null unless UID, package, installation and current signer set all still match. */
    fun resolveCaller(caller: CallerIdentity): AndroidCallerIdentity?

    /** Decode the stored command without loading mail; reject malformed commands. */
    fun operationKind(record: OperationRecord): McpUiOperationKind

    /**
     * Prepare one immutable backend snapshot. fingerprint covers every displayed field and all
     * effective effects. For READ, describe the query/targets without executing it for the caller.
     * This method neither approves nor dispatches the operation.
     */
    suspend fun loadPreview(record: OperationRecord): McpLocalPreview

    /** Schedule existing READY work; durable policy state remains the source of truth. */
    suspend fun enqueue(operationId: String)
}

internal class McpLocalPreview(
    val fingerprint: String,
    val kind: McpUiOperationKind,
    from: List<String> = emptyList(),
    to: List<String> = emptyList(),
    cc: List<String> = emptyList(),
    bcc: List<String> = emptyList(),
    val subject: String? = null,
    val body: String? = null,
    attachments: List<McpUiAttachment> = emptyList(),
    targetDescriptions: List<String> = emptyList(),
) {
    val from: List<String> = java.util.Collections.unmodifiableList(ArrayList(from))
    val to: List<String> = java.util.Collections.unmodifiableList(ArrayList(to))
    val cc: List<String> = java.util.Collections.unmodifiableList(ArrayList(cc))
    val bcc: List<String> = java.util.Collections.unmodifiableList(ArrayList(bcc))
    val attachments: List<McpUiAttachment> = java.util.Collections.unmodifiableList(ArrayList(attachments))
    val targetDescriptions: List<String> = java.util.Collections.unmodifiableList(ArrayList(targetDescriptions))

    override fun toString(): String = "McpLocalPreview(<private approval content>)"
}
