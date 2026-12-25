package app.smallthings.email.feature.mcp.ui

import android.content.Context
import app.smallthings.email.android.R
import app.smallthings.email.feature.mcp.android.AndroidCallerIdentity
import app.smallthings.email.feature.mcp.backend.MailAccount
import app.smallthings.email.feature.mcp.policy.CallerIdentity
import app.smallthings.email.feature.mcp.policy.Capability
import app.smallthings.email.feature.mcp.policy.ConnectionMetadata
import app.smallthings.email.feature.mcp.policy.ConnectionPolicy
import app.smallthings.email.feature.mcp.policy.ConnectionRequestState
import app.smallthings.email.feature.mcp.policy.McpPolicyEngine
import app.smallthings.email.feature.mcp.policy.McpPolicyException
import app.smallthings.email.feature.mcp.policy.OperationRecord
import app.smallthings.email.feature.mcp.policy.OperationState
import app.smallthings.email.feature.mcp.policy.PermissionMode
import app.smallthings.email.feature.mcp.policy.PolicyError
import app.smallthings.email.feature.mcp.storage.BrokerAccessStore
import app.smallthings.email.feature.mcp.storage.legacyAwareHistory
import app.smallthings.email.feature.mcp.storage.retireBrokerSessions
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class McpConnectionLabels(val broker: String, val reference: String?) {
    fun rowDetail(): String = if (reference == null) broker else "$broker\n$reference"
}

/** Uses a stable, noncredential reference only when connection names and app metadata overlap. */
internal fun Context.connectionLabels(
    connection: McpUiConnection,
    connections: List<McpUiConnection>,
): McpConnectionLabels {
    val peers = connections.filter {
        it.id != connection.id && it.name == connection.name && it.broker.label == connection.broker.label
    }
    val broker = if (peers.any { it.broker.packageName != connection.broker.packageName }) {
        getString(R.string.mcp_connection_broker_package, connection.broker.label, connection.broker.packageName)
    } else {
        connection.broker.label
    }
    val sharedBroker = peers.filter { it.broker.packageName == connection.broker.packageName }
    if (sharedBroker.isEmpty()) return McpConnectionLabels(broker, reference = null)

    val id = connection.id
    val length = (minOf(8, id.length)..id.length).firstOrNull { size ->
        sharedBroker.none { it.id.takeLast(size) == id.takeLast(size) }
    } ?: id.length
    return McpConnectionLabels(broker, getString(R.string.mcp_connection_reference, id.takeLast(length)))
}

/** Private, local-only adapter. The durable engine enforces authority again at dispatch/commit. */
internal class DefaultMcpUiController(
    private val services: McpLocalServices,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val now: () -> Long = System::currentTimeMillis,
    private val elapsed: () -> Long = { System.nanoTime() / 1_000_000 },
) : McpUiController {
    private val lock = Mutex()
    private val generation = AtomicLong()
    private val mutableSnapshots = MutableStateFlow(McpUiSnapshot(available = false))
    override val snapshots: StateFlow<McpUiSnapshot> = mutableSnapshots.asStateFlow()
    private var cached: McpBodyPreview? = null

    override suspend fun refresh() = withContext(io) {
        lock.withLock { refreshLocked() }
    }

    override suspend fun setEnabled(enabled: Boolean, expectedRevision: Long) = mutate { engine ->
        engine.setEnabledLocally(enabled, expectedRevision)
    }

    override suspend fun revokeBroker(id: String, expectedRevision: Long) = mutate { engine ->
        // Durable denial comes first. A crash during cleanup cannot restore old token authority.
        engine.withBrokerRevocation {
            services.brokers.grantsForLocalUi().firstOrNull { it.id == id && it.revision == expectedRevision }?.let {
                engine.legacyAwareHistory(services.brokers, it.caller)
            }
            val grant = services.brokers.revoke(id, expectedRevision)
            engine.retireBrokerSessions(services.brokers, grant.caller)
        }
    }

    override suspend fun saveConnection(
        id: String, expectedRevision: Long, name: String, policy: McpUiPolicy,
    ) = mutate { engine ->
        engine.updateConnectionLocally(id, expectedRevision, name, policy.toPolicy())
    }

    override suspend fun revokeConnection(id: String, expectedRevision: Long) = mutate { engine ->
        if (!engine.usesBrokerSessionApproval) {
            engine.revokeConnectionLocally(id, expectedRevision)
        } else {
            engine.withBrokerRevocation {
                val connection = engine.connectionsForLocalUi().firstOrNull { it.id == id } ?: stale()
                if (connection.revision != expectedRevision || connection.revoked) stale()
                engine.legacyAwareHistory(services.brokers, connection.caller)
                services.brokers.grantsForLocalUi().firstOrNull {
                    it.allowed && it.caller == connection.caller
                }?.let { services.brokers.revoke(it.id, it.revision) }
                engine.retireBrokerSessions(services.brokers, connection.caller)
            }
        }
    }

    override suspend fun forgetConnection(id: String, expectedRevision: Long) = mutate { engine ->
        val record = engine.connectionsForLocalUi().firstOrNull { it.id == id } ?: stale()
        if (record.revision != expectedRevision) stale()
        if (!record.revoked) denied()
        // The engine refuses STARTED or unresolved UNKNOWN history. Forget never authorizes a retry.
        engine.deleteConnectionLocally(id, expectedRevision)
    }

    override suspend fun approveConnection(
        id: String, expectedRevision: Long, name: String, policy: McpUiPolicy,
    ) = mutate { engine ->
        engine.approveConnectionLocally(id, expectedRevision, name, policy.toPolicy())
    }

    override suspend fun denyConnection(id: String, expectedRevision: Long) = mutate { engine ->
        engine.denyConnectionLocally(id, expectedRevision)
    }

    override suspend fun beginBrokerReview(selector: String): McpUiBrokerConsent? = readLocal(reportFailure = true) {
        val engine = services.engine()
        engine.withBrokerRevocation {
            val choice = services.brokers.availableForLocalUi().find { it.selector == selector }
                ?: return@withBrokerRevocation null
            val identity = services.resolveCaller(choice.caller) ?: return@withBrokerRevocation null
            if (engine.hasSessionApproval(choice.caller)) return@withBrokerRevocation null
            val ticket = services.brokers.reviewAvailable(choice, identity.label)
            McpUiBrokerConsent(ticket.nonce, McpUiBroker(identity.label, identity.packageName), ticket.expiresAt)
        }
    }

    override suspend fun brokerConsent(nonce: String): McpUiBrokerConsent? = readLocal(reportFailure = true) {
        val ticket = services.brokers.consent(nonce) ?: return@readLocal null
        val identity = services.resolveCaller(ticket.caller) ?: return@readLocal null
        McpUiBrokerConsent(nonce, McpUiBroker(identity.label, identity.packageName), ticket.expiresAt)
    }

    override suspend fun approveBroker(nonce: String) = mutate { engine ->
        engine.withBrokerRevocation {
            val ticket = services.brokers.consent(nonce) ?: stale()
            if (services.resolveCaller(ticket.caller) == null) denied()
            val revoked = services.brokers.grantsForLocalUi().filter { !it.allowed }
            // Cleanup runs outside the broker monitor; no broker-to-policy lock inversion.
            revoked.forEach { engine.revokeCallerLocally(it.caller) }
            if (!services.brokers.allowed(ticket.caller) && revoked.none { it.caller == ticket.caller }) {
                // Regrant never revives a previous token or an approved-but-unclaimed request.
                engine.revokeCallerLocally(ticket.caller)
            }
            if (services.resolveCaller(ticket.caller) == null) denied()
            services.brokers.approve(nonce, revoked.associate { it.id to it.revision })
            val global = engine.globalPolicyForLocalUi()
            // Only first-time setup may enable access; a later user disable must remain in force.
            if (!global.enabled && global.revision == 0L) engine.setEnabledLocally(true, global.revision)
        }
    }

    override suspend fun denyBroker(nonce: String) = mutate { _ ->
        if (services.brokers.consent(nonce) == null) stale()
        services.brokers.deny(nonce)
    }

    override suspend fun operationReview(id: String, expectedRevision: Long): McpUiOperationReview? {
        val requestedGeneration = generation.incrementAndGet()
        return readLocal {
            cached = null
            val engine = services.engine()
            val record = pending(engine, id, expectedRevision)
            val preview = services.loadPreview(record)
            if (preview.fingerprint != record.fingerprint) stale()
            if (preview.kind != services.operationKind(record)) stale()
            // Preparation may suspend. Re-read policy and PM identity before publishing content.
            pending(engine, id, expectedRevision, record.fingerprint)
            if (requestedGeneration != generation.get()) return@readLocal null
            val request = requestUi(engine, record, preview.kind, preview.subject)
            pending(engine, id, expectedRevision, record.fingerprint)
            val review = McpUiOperationReview(
                request = request, fingerprint = preview.fingerprint,
                from = preview.from, to = preview.to, cc = preview.cc, bcc = preview.bcc,
                subject = preview.subject, targetDescriptions = preview.targetDescriptions,
                attachments = preview.attachments,
            )
            val entry = McpBodyPreview(
                id, expectedRevision, preview.fingerprint, requestedGeneration, elapsed(), review, preview.body,
            )
            if (requestedGeneration != generation.get()) return@readLocal null
            cached = entry
            review.copy(body = entry.firstPage())
        }
    }

    override suspend fun operationBodyPage(
        id: String, expectedRevision: Long, fingerprint: String, cursor: String,
    ): McpUiBodyPage? = readLocal {
        val entry = cached ?: return@readLocal null
        if (!cacheCurrent(entry) || entry.id != id || entry.revision != expectedRevision ||
            entry.fingerprint != fingerprint
        ) {
            cached = null
            return@readLocal null
        }
        pending(services.engine(), id, expectedRevision, fingerprint)
        if (cached !== entry || !cacheCurrent(entry)) {
            cached = null
            return@readLocal null
        }
        entry.page(cursor)
    }

    override suspend fun approveOperation(id: String, expectedRevision: Long, fingerprint: String) =
        mutate { engine ->
            val record = pending(engine, id, expectedRevision, fingerprint)
            val preview = services.loadPreview(record)
            if (preview.fingerprint != fingerprint || preview.kind != services.operationKind(record)) stale()
            pending(engine, id, expectedRevision, fingerprint)
            engine.approveOperationLocally(id, fingerprint)
            // READY has already committed. The runtime must also resume READY records after restart.
            services.enqueue(id)
        }

    override suspend fun denyOperation(id: String, expectedRevision: Long) = mutate { engine ->
        val record = engine.operationForLocalUi(id)
        if (record.createdAt != expectedRevision || record.state != OperationState.PENDING) stale()
        engine.denyOperationLocally(id, record.fingerprint)
    }

    override suspend fun allowNewAttempt(id: String, expectedRevision: Long, expectedFingerprint: String) =
        mutate { engine ->
            val record = engine.operationForLocalUi(id)
            if (record.createdAt != expectedRevision || record.fingerprint != expectedFingerprint ||
                record.state != OperationState.UNKNOWN || record.retryAllowedByUser
            ) stale()
            // Local acknowledgement only: preserve the old operation/key and never prepare or enqueue it.
            // Revoked principals can clear ambiguity without receiving a new grant or restoring access.
            engine.allowNewAttemptLocally(id, expectedFingerprint)
        }

    private fun pending(
        engine: McpPolicyEngine, id: String, revision: Long, fingerprint: String? = null,
    ): OperationRecord {
        val record = engine.operationForLocalUi(id)
        if (record.createdAt != revision || record.state != OperationState.PENDING ||
            (fingerprint != null && record.fingerprint != fingerprint)
        ) stale()
        if (!hasAuthority(engine, record)) denied()
        return record
    }

    private fun hasAuthority(engine: McpPolicyEngine, record: OperationRecord): Boolean {
        val global = engine.globalPolicyForLocalUi()
        if (!global.enabled || global.revision != record.globalRevision || record.expiresAt <= now()) return false
        val connection = engine.connectionsForLocalUi().firstOrNull { it.id == record.connectionId } ?: return false
        return !connection.revoked && connection.caller == record.caller &&
            connection.revision == record.connectionRevision &&
            connection.policy.accountIds.containsAll(record.requestedAccountIds) &&
            connection.policy.mode(record.capability) != PermissionMode.DENY &&
            services.brokers.allowed(record.caller) && services.resolveCaller(record.caller) != null
    }

    private fun cacheCurrent(entry: McpBodyPreview): Boolean {
        val age = elapsed() - entry.createdElapsed
        return entry.generation == generation.get() && age >= 0 && age < McpBodyPreview.TTL_MILLIS
    }

    private suspend fun refreshLocked() {
        try {
            val engine = services.engine()
            val accounts = services.localAccounts().map { McpUiAccount(it.id, it.name, it.email) }
            val global = engine.globalPolicyForLocalUi()
            val connections = engine.connectionsForLocalUi()
            val accountNames = accounts.associate { it.id to accountLabel(it.title, it.detail) }
            val connectionNames = connections.associate { it.id to it.label }
            val operations = engine.pendingOperationsForLocalUi().filter { hasAuthority(engine, it) }
            cached?.let { entry ->
                if (!cacheCurrent(entry) || operations.none {
                        it.id == entry.id && it.createdAt == entry.revision && it.fingerprint == entry.fingerprint
                    }
                ) cached = null
            }
            val (approved, saved) = services.brokers.grantsForLocalUi().filter { it.allowed }.partition {
                !engine.usesBrokerSessionApproval || engine.hasSessionApproval(it.caller)
            }
            val approvedIds = approved.associate { it.caller to it.id }
            val choices = services.brokers.availableForLocalUi().mapNotNull { choice ->
                val identity = services.resolveCaller(choice.caller) ?: return@mapNotNull null
                if (engine.hasSessionApproval(choice.caller)) return@mapNotNull null
                choice.caller to McpUiAvailableBroker(choice.selector,
                    McpUiBroker(identity.label, identity.packageName), choice.expiresAt)
            }.toMap()
            val pending = services.brokers.pendingForLocalUi().filter {
                it.expiresAt > now() && services.resolveCaller(it.caller) != null &&
                    if (engine.usesBrokerSessionApproval) !engine.hasSessionApproval(it.caller)
                    else !services.brokers.allowed(it.caller)
            }
            val reviewing = pending.map { it.caller }.toSet()
            mutableSnapshots.value = McpUiSnapshot(
                accounts = accounts,
                connections = connections.map { connectionUi(it, approvedIds[it.caller]) },
                connectionRequests = engine.connectionRequestsForLocalUi().filter {
                    !engine.usesBrokerSessionApproval && global.enabled && it.state == ConnectionRequestState.PENDING &&
                        it.expiresAt > now() && services.brokers.allowed(it.caller) &&
                        services.resolveCaller(it.caller) != null
                }.map {
                    McpUiConnectionRequest(it.id, it.createdAt, it.label, brokerUi(it.caller), it.expiresAt)
                },
                operationRequests = operations.map {
                    requestUi(it, connectionNames, accountNames, services.operationKind(it), null)
                },
                recoveryRequests = engine.unresolvedUnknownOperationsForLocalUi().map {
                    McpUiRecoveryRequest(
                        id = it.id, revision = it.createdAt, fingerprint = it.fingerprint,
                        connectionName = connectionNames[it.connectionId] ?: "Connection",
                        capability = McpUiCapability.valueOf(it.capability.name),
                        clientOperationId = it.clientOperationId, createdAtMillis = it.createdAt,
                    )
                },
                available = true, enabled = global.enabled, revision = global.revision,
                availableBrokers = (choices - saved.map { it.caller }.toSet()).values.toList(),
                savedPairings = saved.filterNot { it.caller in reviewing }.map {
                    McpUiSavedPairing(McpUiBrokerGrant(it.id, it.revision, brokerUi(it.caller)), choices[it.caller])
                },
                pendingBrokers = pending.map { McpUiBrokerConsent(it.nonce, brokerUi(it.caller), it.expiresAt) },
                brokers = approved.map {
                    McpUiBrokerGrant(it.id, it.revision, brokerUi(it.caller))
                },
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            cached = null
            mutableSnapshots.value = McpUiSnapshot(available = false)
        }
    }

    private suspend fun requestUi(
        engine: McpPolicyEngine, record: OperationRecord, kind: McpUiOperationKind, subject: String?,
    ): McpUiOperationRequest = requestUi(
        record,
        engine.connectionsForLocalUi().associate { it.id to it.label },
        services.localAccounts().associate { it.id to accountLabel(it.name, it.email) },
        kind, subject,
    )

    private fun requestUi(
        record: OperationRecord, connectionNames: Map<String, String>, accountNames: Map<String, String>,
        kind: McpUiOperationKind, subject: String?,
    ) = McpUiOperationRequest(
        id = record.id, revision = record.createdAt,
        connectionName = connectionNames[record.connectionId] ?: "Connection",
        accountName = record.requestedAccountIds.map { accountNames[it] ?: "Unavailable account" }.joinToString(", "),
        kind = kind, subject = subject, expiresAtMillis = record.expiresAt,
    )

    private fun accountLabel(name: String, email: String?): String {
        val title = name.trim()
        val address = email.orEmpty().trim()
        return when {
            address.isEmpty() -> title
            title.isEmpty() || title == address -> address
            else -> "$title ($address)"
        }
    }

    private fun connectionUi(record: ConnectionMetadata, brokerGrantId: String?) = McpUiConnection(
        id = record.id, revision = record.revision, name = record.label, broker = brokerUi(record.caller),
        policy = McpUiPolicy(
            record.policy.accountIds.toSet(),
            McpUiCapability.entries.associateWith { capability ->
                McpUiDecision.valueOf(record.policy.mode(Capability.valueOf(capability.name)).name)
            },
        ),
        enabled = !record.revoked && services.brokers.allowed(record.caller) &&
            services.resolveCaller(record.caller) != null,
        revoked = record.revoked, brokerGrantId = brokerGrantId,
    )

    private fun brokerUi(caller: CallerIdentity): McpUiBroker {
        val identity = services.resolveCaller(caller)
        return McpUiBroker(identity?.label ?: caller.packageName, caller.packageName)
    }

    private fun McpUiPolicy.toPolicy() = ConnectionPolicy(
        accountIds.toSet(),
        Capability.entries.associateWith { PermissionMode.valueOf(decision(McpUiCapability.valueOf(it.name)).name) },
    )

    private suspend fun mutate(block: suspend (McpPolicyEngine) -> Unit): McpUiOutcome {
        generation.incrementAndGet()
        return withContext(io) {
            lock.withLock {
                cached = null
                val outcome = try {
                    block(services.engine())
                    McpUiOutcome.APPLIED
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: McpPolicyException) {
                    when (failure.code) {
                        PolicyError.DENIED -> McpUiOutcome.DENIED
                        PolicyError.CONFLICT, PolicyError.EXPIRED, PolicyError.NOT_FOUND,
                        PolicyError.ALREADY_CLAIMED -> McpUiOutcome.STALE
                        else -> McpUiOutcome.UNAVAILABLE
                    }
                } catch (_: Exception) {
                    McpUiOutcome.UNAVAILABLE
                }
                refreshLocked()
                outcome
            }
        }
    }

    private suspend fun <T> readLocal(reportFailure: Boolean = false, block: suspend () -> T?): T? = withContext(io) {
        lock.withLock {
            try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                cached = null
                if (reportFailure) throw failure
                null
            }
        }
    }

    private fun stale(): Nothing = throw McpPolicyException(PolicyError.CONFLICT)
    private fun denied(): Nothing = throw McpPolicyException(PolicyError.DENIED)
}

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
