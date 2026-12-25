package app.smallthings.email.feature.mcp.policy

import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Identity resolved from Binder and PackageManager, never from MCP arguments. */
class CallerIdentity(
    val uid: Int,
    val packageName: String,
    val firstInstallTime: Long,
    signerDigests: List<String>,
) {
    val signerDigests: List<String> = java.util.Collections.unmodifiableList(ArrayList(signerDigests))

    init {
        require(uid >= 0 && firstInstallTime >= 0)
        require(packageName.length <= 255 && Regex("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+").matches(packageName))
        require(this.signerDigests.size in 1..8 && this.signerDigests == this.signerDigests.distinct().sorted())
        require(this.signerDigests.all { SECRET.matches(it) })
    }

    fun copy(
        uid: Int = this.uid,
        packageName: String = this.packageName,
        firstInstallTime: Long = this.firstInstallTime,
        signerDigests: List<String> = this.signerDigests,
    ) = CallerIdentity(uid, packageName, firstInstallTime, signerDigests)

    override fun equals(other: Any?): Boolean = other is CallerIdentity && uid == other.uid &&
        packageName == other.packageName && firstInstallTime == other.firstInstallTime && signerDigests == other.signerDigests

    override fun hashCode(): Int = arrayOf(uid, packageName, firstInstallTime, signerDigests).contentHashCode()
    override fun toString(): String = "CallerIdentity(<verified Android caller>)"

    companion object {
        internal val SECRET = Regex("[0-9a-f]{64}")
    }
}

enum class Capability { READ, DRAFT_WRITE, MESSAGE_MODIFY, TRASH, PERMANENT_DELETE, SEND, APPLICATION }
enum class PermissionMode { ALLOW, ASK, DENY }

class ConnectionPolicy(accountIds: Set<String>, permissions: Map<Capability, PermissionMode>) {
    val accountIds: Set<String> = frozenSet(accountIds)
    val permissions: Map<Capability, PermissionMode> = java.util.Collections.unmodifiableMap(LinkedHashMap(permissions))

    fun copy(accountIds: Set<String> = this.accountIds, permissions: Map<Capability, PermissionMode> = this.permissions) =
        ConnectionPolicy(accountIds, permissions)

    override fun equals(other: Any?): Boolean = other is ConnectionPolicy &&
        accountIds == other.accountIds && permissions == other.permissions

    override fun hashCode(): Int = 31 * accountIds.hashCode() + permissions.hashCode()

    fun mode(capability: Capability): PermissionMode = permissions[capability] ?: PermissionMode.DENY

    companion object {
        /** A proposal shown in local UI; never a grant until the user approves it. */
        fun proposed(accountIds: Set<String>) = ConnectionPolicy(
            accountIds = accountIds,
            permissions = mapOf(
                Capability.READ to PermissionMode.ALLOW,
                Capability.DRAFT_WRITE to PermissionMode.ALLOW,
                Capability.MESSAGE_MODIFY to PermissionMode.ALLOW,
                Capability.TRASH to PermissionMode.ASK,
                Capability.PERMANENT_DELETE to PermissionMode.DENY,
                Capability.SEND to PermissionMode.ASK,
            ),
        )
    }

    override fun toString(): String = "ConnectionPolicy(<local account scope>)"
}

enum class ConnectionRequestState { PENDING, APPROVED, CLAIMED, DENIED, EXPIRED }

data class ConnectionRequestRecord(
    val id: String,
    val caller: CallerIdentity,
    val label: String,
    val proofHash: String,
    val createdAt: Long,
    val expiresAt: Long,
    val state: ConnectionRequestState,
    val approvedPolicy: ConnectionPolicy? = null,
    val connectionId: String? = null,
) {
    override fun toString(): String = "ConnectionRequestRecord(id=" + id + ", state=" + state + ")"
}

data class ConnectionRecord(
    val id: String,
    val caller: CallerIdentity,
    val label: String,
    val policy: ConnectionPolicy,
    val revision: Long,
    val tokenHash: String,
    val createdAt: Long,
    val revoked: Boolean = false,
    val sessionCredentials: List<SessionCredential> = emptyList(),
    internal val sessionSigningKey: String? = null,
) {
    override fun toString(): String = "ConnectionRecord(id=" + id + ", revision=" + revision + ", revoked=" + revoked + ")"
}

/** Local settings receives authority metadata without credentials or signing keys. */
internal class ConnectionMetadata(record: ConnectionRecord) {
    val id = record.id
    val caller = record.caller
    val label = record.label
    val policy = record.policy
    val revision = record.revision
    val revoked = record.revoked
}

data class SessionCredential(val hash: String, val expiresAt: Long) {
    override fun toString(): String = "SessionCredential(<redacted>)"
}

internal const val MAX_LEGACY_CONNECTION_SESSIONS = 64

class ConnectionRequestTicket internal constructor(
    val requestId: String,
    val proof: String,
    val approved: Boolean,
) {
    override fun toString(): String = "ConnectionRequestTicket(<redacted>)"
}

class ClaimedConnection internal constructor(val connectionId: String, val token: String) {
    override fun toString(): String = "ClaimedConnection(<redacted>)"
}

/** Account scope is authoritative output for MailAccess, not caller-supplied scope. */
class PreparationGrant internal constructor(
    val connectionId: String,
    val caller: CallerIdentity,
    val connectionRevision: Long,
    val globalRevision: Long,
    val capability: Capability,
    requestedAccountIds: Set<String>,
    val policy: ConnectionPolicy,
    val expiresAt: Long,
    internal val preparedAt: Long,
    internal val engineInstance: Any,
    internal val recoveryEpoch: Long,
) {
    val requestedAccountIds: Set<String> = frozenSet(requestedAccountIds)
    val allowedAccountIds: Set<String> get() = policy.accountIds
    override fun toString(): String = "PreparationGrant(<redacted>)"
}

/** canonicalCommand comes from validated typed arguments; fingerprint covers the prepared mail snapshot. */
data class OperationSpec(
    val canonicalCommand: String,
    val fingerprint: String,
    val summary: String,
) {
    override fun toString(): String = "OperationSpec(<redacted>)"
}

enum class OperationState { PENDING, READY, STARTED, SUCCEEDED, FAILED, UNKNOWN, DENIED, CANCELLED, EXPIRED }

data class OperationRecord(
    val id: String,
    val connectionId: String,
    val caller: CallerIdentity,
    val connectionRevision: Long,
    val globalRevision: Long,
    val clientOperationId: String,
    val capability: Capability,
    val requestedAccountIds: Set<String>,
    val canonicalCommand: String?,
    val commandHash: String,
    val fingerprint: String,
    val summary: String,
    val createdAt: Long,
    val expiresAt: Long,
    val state: OperationState,
    val dispatchNonce: String? = null,
    val commitAttempted: Boolean = false,
    val resultJson: String? = null,
    val errorCode: String? = null,
    val retryAllowedByUser: Boolean = false,
) {
    override fun toString(): String = "OperationRecord(id=" + id + ", state=" + state + ")"
}

/** Safe for remote status: deliberately excludes canonical mail content, summary, and credentials. */
data class OperationView(
    val id: String,
    val state: OperationState,
    val resultJson: String?,
    val errorCode: String?,
) {
    override fun toString(): String = "OperationView(id=" + id + ", state=" + state + ")"
}

class DispatchPermit internal constructor(
    val operationId: String,
    internal val nonce: String,
    val policy: ConnectionPolicy,
    val fingerprint: String,
) {
    val allowedAccountIds: Set<String> get() = policy.accountIds
    override fun toString(): String = "DispatchPermit(<redacted>)"
}

data class PolicyState(
    val enabled: Boolean = false,
    val revision: Long = 0,
    val connections: Map<String, ConnectionRecord> = emptyMap(),
    val connectionRequests: Map<String, ConnectionRequestRecord> = emptyMap(),
    val operations: Map<String, OperationRecord> = emptyMap(),
) {
    override fun toString(): String = "PolicyState(<private connection journal>)"
}

data class PolicyUpdate<T>(val state: PolicyState, val value: T)

/**
 * Serialize transactions and durably commit the new state before returning its value.
 * On corruption/write failure throw; never substitute an enabled empty state.
 * All writes must go through the single McpPolicyEngine instance.
 * Store in credential-protected, backup-excluded app storage. Never log state/payloads.
 */
interface PolicyRepository {
    fun <T> transact(change: (PolicyState) -> PolicyUpdate<T>): T
}

enum class PolicyError {
    DENIED, INVALID_REQUEST, EXPIRED, CONFLICT, LIMIT_REACHED, OUTCOME_UNKNOWN, NOT_FOUND, ALREADY_CLAIMED,
}

class McpPolicyException(val code: PolicyError) : IllegalStateException(code.name.lowercase())

data class PolicyLimits(
    val connectionRequestTtlMs: Long = 10 * 60_000L,
    val preparationTtlMs: Long = 60_000L,
    val operationTtlMs: Long = 10 * 60_000L,
    val maxConnections: Int = 64,
    val maxConnectionRecords: Int = 256,
    val maxConnectionRequestRecords: Int = 512,
    val maxPendingConnectionRequests: Int = 16,
    val maxPendingOperations: Int = 64,
    val maxStoredOperations: Int = 10_000,
    val maxRetainedPayloadBytes: Long = 4L * 1024 * 1024,
    val maxCommandBytes: Int = 16_384,
    val maxResultBytes: Int = 12_288,
)

data class GlobalPolicyView(val enabled: Boolean, val revision: Long)

internal fun <T> frozenSet(values: Collection<T>): Set<T> =
    java.util.Collections.unmodifiableSet(LinkedHashSet(values))

/** Fixed-size expiring credentials. The private signing key stays in the policy journal. */
internal object McpSessionTokens {
    const val LIFETIME_MS = 24 * 60 * 60_000L
    private const val EXPIRY_HEX_LENGTH = 12
    private const val PAYLOAD_HEX_LENGTH = 32
    private const val MAX_EXPIRY = 0xffffffffffffL
    private const val TAG_BYTES = 16
    private const val DOMAIN = "email-mcp-session-v1:"

    fun issue(connectionId: String, key: String, expiresAt: Long, nonce: String): String {
        require(expiresAt in 1..MAX_EXPIRY && nonce.length == PAYLOAD_HEX_LENGTH - EXPIRY_HEX_LENGTH)
        val payload = expiresAt.toString(16).padStart(EXPIRY_HEX_LENGTH, '0') + nonce
        return payload + authenticator(connectionId, key, payload)
    }

    fun expiresAt(connectionId: String, key: String, token: String, now: Long): Long? {
        val expiresAt = token.take(EXPIRY_HEX_LENGTH).toLongOrNull(16) ?: return null
        if (now < 0 || expiresAt <= now || expiresAt - now > LIFETIME_MS) return null
        val payload = token.take(PAYLOAD_HEX_LENGTH)
        val actual = token.drop(PAYLOAD_HEX_LENGTH).toByteArray(Charsets.US_ASCII)
        val expected = authenticator(connectionId, key, payload).toByteArray(Charsets.US_ASCII)
        return expiresAt.takeIf { MessageDigest.isEqual(expected, actual) }
    }

    private fun authenticator(connectionId: String, key: String, payload: String): String {
        val bytes = ByteArray(key.length / 2) { index ->
            key.substring(index * 2, index * 2 + 2).toInt(16).toByte()
        }
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(bytes, "HmacSHA256"))
        val tag = mac.doFinal((DOMAIN + connectionId + ":" + payload).toByteArray(Charsets.US_ASCII))
        return tag.take(TAG_BYTES).joinToString("") { "%02x".format(it) }
    }
}
