package app.smallthings.email.feature.mcp.policy

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * One instance per app process. Trusted local UI alone may call methods ending in Locally.
 * The repository is private to this engine; external writes would bypass commit/revocation ordering.
 */
class McpPolicyEngine(
    private val repository: PolicyRepository,
    private val isPrincipalCurrent: (CallerIdentity) -> Boolean,
    private val clock: () -> Long = System::currentTimeMillis,
    private val newSecret: () -> String = secureSecrets(),
    private val limits: PolicyLimits = PolicyLimits(),
    private val isAccountAvailable: (String) -> Boolean = { true },
    private val connectedAccountIds: (() -> Set<String>)? = null,
    private val hasCachedBrokerGrant: (CallerIdentity) -> Boolean = { true },
    private val hasFullBrokerApproval: ((CallerIdentity) -> Boolean)? = null,
) {
    private val lock = ReentrantLock()
    private var committedState: PolicyState? = null
    private val retiringAccounts = mutableSetOf<String>()
    private val engineInstance = Any()
    private var recoveryEpoch = 0L
    private val recoveryBarriers = mutableListOf<RecoveryBarrier>()

    private data class RecoveryBarrier(
        val epoch: Long, val capability: Capability, val accounts: Set<String>,
        val fingerprint: String, val commandHash: String, val expiresAt: Long,
    )


    init {
        require(hasFullBrokerApproval == null || connectedAccountIds != null)
        require(limits.connectionRequestTtlMs > 0 && limits.preparationTtlMs > 0 && limits.operationTtlMs > 0)
        require(limits.maxConnections > 0 && limits.maxPendingConnectionRequests > 0)
        require(limits.maxConnectionRecords >= limits.maxConnections && limits.maxConnectionRequestRecords >= limits.maxPendingConnectionRequests)
        require(limits.maxRetainedPayloadBytes >= limits.maxCommandBytes + limits.maxResultBytes)
        require(limits.maxPendingOperations > 0 && limits.maxStoredOperations > 0)
        require(limits.maxCommandBytes in 1..65_536 && limits.maxResultBytes in 1..16_384)
        transaction { state ->
            val recovered = state.operations.updateRecords { operation ->
                if (operation.state == OperationState.STARTED) {
                    operation.copy(state = OperationState.UNKNOWN, errorCode = "outcome_unknown", dispatchNonce = null, canonicalCommand = null)
                } else {
                    operation
                }
            }
            PolicyUpdate(if (recovered === state.operations) state else state.copy(operations = recovered), Unit)
        }
    }

    /** Persist retirement before the account or its mail is removed. */
    fun withAccountRetirement(accountId: String, removeAccount: () -> Unit) {
        lock.withLock {
            if (accountId in retiringAccounts) return
            transaction { state ->
                val affectedConnections = state.connections.values
                    .filter { accountId in it.policy.accountIds }
                    .mapTo(mutableSetOf()) { it.id }
                val connections = state.connections.mapValues { (id, connection) ->
                    if (id in affectedConnections) {
                        connection.copy(
                            policy = connection.policy.copy(accountIds = connection.policy.accountIds - accountId),
                            revision = advance(connection.revision),
                        )
                    } else {
                        connection
                    }
                }
                val requests = state.connectionRequests.mapValues { (_, request) ->
                    if (request.approvedPolicy?.accountIds?.contains(accountId) == true) {
                        request.copy(state = ConnectionRequestState.DENIED, approvedPolicy = null)
                    } else {
                        request
                    }
                }
                val operations = cancelUncommitted(state.operations) { it.connectionId in affectedConnections }
                PolicyUpdate(state.copy(connections = connections, connectionRequests = requests, operations = operations), Unit)
            }
            retiringAccounts.add(accountId)
        }
        try {
            // Mail operations take the database lock before the policy lock.
            removeAccount()
        } finally {
            lock.withLock { retiringAccounts.remove(accountId) }
        }
    }

    fun isEnabled(): Boolean = transaction { PolicyUpdate(it, it.enabled) }

    fun globalPolicyForLocalUi(): GlobalPolicyView = transaction { PolicyUpdate(it, GlobalPolicyView(it.enabled, it.revision)) }

    fun setEnabledLocally(enabled: Boolean, expectedGlobalRevision: Long) = transaction { state ->
        if (state.revision != expectedGlobalRevision) fail(PolicyError.CONFLICT)
        if (connectedAccountIds != null || state.enabled == enabled) return@transaction PolicyUpdate(state, Unit)
        var updated = state.copy(enabled = enabled, revision = advance(state.revision))
        if (!enabled) {
            updated = updated.copy(
                connectionRequests = updated.connectionRequests.mapValues { (_, request) ->
                    if (request.state in openConnectionRequests) {
                        request.copy(state = ConnectionRequestState.DENIED, approvedPolicy = null)
                    } else {
                        request
                    }
                },
                operations = cancelUncommitted(updated.operations) { true },
            )
        }
        PolicyUpdate(updated, Unit)
    }

    internal val usesBrokerSessionApproval: Boolean get() = hasFullBrokerApproval != null

    internal fun hasSessionApproval(caller: CallerIdentity): Boolean = transaction { state ->
        PolicyUpdate(state, principalCurrent(caller) && sessionApproved(state, caller))
    }

    private fun sessionApproved(state: PolicyState, caller: CallerIdentity): Boolean =
        hasFullBrokerApproval?.invoke(caller) == true ||
            state.connections.values.any { it.caller == caller && !it.revoked }

    fun requestConnection(caller: CallerIdentity, label: String): ConnectionRequestTicket = transaction { state ->
        requireEnabled(state)
        requireCurrent(caller)
        validateLabel(label)
        val approvedPolicy = if (usesBrokerSessionApproval) {
            if (!sessionApproved(state, caller)) fail(PolicyError.DENIED)
            fullConnectionPolicy(checkNotNull(connectedAccountIds)())
        } else null
        val requests = if (usesBrokerSessionApproval) sessionRequests(state) else state.connectionRequests
        if (requests.size >= limits.maxConnectionRequestRecords ||
            requests.values.count { it.state in openConnectionRequests } >= limits.maxPendingConnectionRequests
        ) fail(PolicyError.LIMIT_REACHED)
        val id = freshSecret(state)
        val proof = freshSecret(state, setOf(id))
        val now = clock()
        val request = ConnectionRequestRecord(
            id, caller, label.trim(), hash(proof), now, expires(now, limits.connectionRequestTtlMs),
            if (approvedPolicy == null) ConnectionRequestState.PENDING else ConnectionRequestState.APPROVED,
            approvedPolicy,
        )
        PolicyUpdate(
            state.copy(connectionRequests = requests + (id to request)),
            ConnectionRequestTicket(id, proof, approved = approvedPolicy != null),
        )
    }

    private fun sessionRequests(state: PolicyState): Map<String, ConnectionRequestRecord> {
        val (open, terminal) = state.connectionRequests.values.partition { it.state in openConnectionRequests }
        // Terminal proofs can never be claimed again. Keep a small replay-diagnostic tail
        // and all unclaimed handshakes so completed reconnects do not exhaust the journal.
        val room = (limits.maxConnectionRequestRecords - limits.maxPendingConnectionRequests)
            .coerceIn(0, MAX_TERMINAL_SESSION_REQUESTS)
        val recent = terminal.sortedWith(compareByDescending<ConnectionRequestRecord> { it.createdAt }.thenBy { it.id })
            .take(room)
        return (open + recent).associateBy { it.id }
    }

    fun connectionRequestStatus(caller: CallerIdentity, requestId: String, proof: String): ConnectionRequestState =
        transaction { state ->
            requireEnabled(state)
            val request = ownedRequest(state, caller, requestId, proof)
            PolicyUpdate(state, request.state)
        }

    fun approveConnectionLocally(requestId: String, expectedCreatedAt: Long, label: String, policy: ConnectionPolicy) = transaction { state ->
        requireEnabled(state)
        validateLabel(label)
        val request = state.connectionRequests[requestId] ?: fail(PolicyError.NOT_FOUND)
        if (request.createdAt != expectedCreatedAt) fail(PolicyError.CONFLICT)
        requireCurrent(request.caller)
        if (request.state != ConnectionRequestState.PENDING) fail(PolicyError.CONFLICT)
        val approved = request.copy(
            label = label.trim(),
            state = ConnectionRequestState.APPROVED,
            approvedPolicy = checkedPolicy(policy),
        )
        PolicyUpdate(state.copy(connectionRequests = state.connectionRequests + (requestId to approved)), Unit)
    }

    fun denyConnectionLocally(requestId: String, expectedCreatedAt: Long) = transaction { state ->
        val request = state.connectionRequests[requestId] ?: fail(PolicyError.NOT_FOUND)
        if (request.createdAt != expectedCreatedAt) fail(PolicyError.CONFLICT)
        if (request.state !in openConnectionRequests) fail(PolicyError.CONFLICT)
        val denied = request.copy(state = ConnectionRequestState.DENIED, approvedPolicy = null)
        PolicyUpdate(state.copy(connectionRequests = state.connectionRequests + (requestId to denied)), Unit)
    }

    /** The raw token is returned only after its hash and CLAIMED state commit, and never again. */
    fun claimConnection(caller: CallerIdentity, requestId: String, proof: String): ClaimedConnection =
        transaction { state ->
            requireEnabled(state)
            val request = ownedRequest(state, caller, requestId, proof)
            if (request.state == ConnectionRequestState.CLAIMED) fail(PolicyError.ALREADY_CLAIMED)
            val reusable = if (usesBrokerSessionApproval) {
                if (!sessionApproved(state, caller)) fail(PolicyError.DENIED)
                state.connections.values.filter { it.caller == caller && !it.revoked }
                    .minWithOrNull(compareBy<ConnectionRecord> { it.createdAt }.thenBy { it.id })
            } else null
            if (request.state != ConnectionRequestState.APPROVED &&
                !(usesBrokerSessionApproval && request.state == ConnectionRequestState.PENDING)
            ) fail(PolicyError.DENIED)
            val connections = if (reusable == null) connectionsForNewClaim(state) else state.connections
            val policy = connectedAccountIds?.let { fullConnectionPolicy(it()) } ?: request.approvedPolicy
                ?: fail(PolicyError.DENIED)
            val id = reusable?.id ?: freshSecret(state)
            val signingKey = if (usesBrokerSessionApproval) {
                reusable?.sessionSigningKey ?: freshSecret(state, setOf(id))
            } else null
            val token = if (signingKey == null) {
                freshSecret(state, setOf(id))
            } else {
                val nonce = freshSecret(state, setOf(id, signingKey)).takeLast(20)
                McpSessionTokens.issue(id, signingKey, expires(clock(), McpSessionTokens.LIFETIME_MS), nonce)
            }
            // Keep the record and revision so accepted operations and receipts survive reconnect.
            val base = reusable ?: ConnectionRecord(id, caller, request.label, policy, 0, hash(signingKey ?: token), clock())
            val connection = if (signingKey != null && base.sessionSigningKey == null) {
                val legacy = if (reusable != null && base.sessionCredentials.isEmpty()) {
                    listOf(SessionCredential(base.tokenHash, expires(clock(), McpSessionTokens.LIFETIME_MS)))
                } else base.sessionCredentials
                base.copy(sessionCredentials = legacy, sessionSigningKey = signingKey)
            } else base
            val claimed = request.copy(state = ConnectionRequestState.CLAIMED, approvedPolicy = null, connectionId = id)
            PolicyUpdate(
                state.copy(
                    connections = connections + (id to connection),
                    connectionRequests = state.connectionRequests + (requestId to claimed),
                ),
                ClaimedConnection(id, token),
            )
        }

    private fun connectionsForNewClaim(state: PolicyState): Map<String, ConnectionRecord> {
        val connections = state.connections
        if (connections.size > limits.maxConnectionRecords ||
            connections.values.count { !it.revoked } >= limits.maxConnections
        ) fail(PolicyError.LIMIT_REACHED)
        if (connections.size < limits.maxConnectionRecords) return connections

        // Retained receipts, recovery records and handshake proofs keep their original connection.
        val referenced = state.operations.values.mapTo(mutableSetOf()) { it.connectionId }
        state.connectionRequests.values.mapNotNullTo(referenced) { it.connectionId }
        val oldest = connections.values.asSequence()
            .filter { it.revoked && it.id !in referenced }
            .minWithOrNull(compareBy<ConnectionRecord> { it.createdAt }.thenBy { it.id })
            ?: fail(PolicyError.LIMIT_REACHED)
        return connections - oldest.id
    }

    private fun sessionExpiration(connection: ConnectionRecord, token: String, digest: String, now: Long): Long? {
        val key = connection.sessionSigningKey
        if (key != null) {
            McpSessionTokens.expiresAt(connection.id, key, token, now)?.let { return it }
        } else if (connection.sessionCredentials.isEmpty() && constantEquals(connection.tokenHash, digest)) {
            return Long.MAX_VALUE
        }
        return connection.sessionCredentials.firstOrNull {
            it.expiresAt > now && constantEquals(it.hash, digest)
        }?.expiresAt
    }

    fun updateConnectionLocally(connectionId: String, expectedRevision: Long, label: String, policy: ConnectionPolicy) = transaction { state ->
        requireEnabled(state)
        validateLabel(label)
        val connection = state.connections[connectionId] ?: fail(PolicyError.NOT_FOUND)
        if (connection.revision != expectedRevision) fail(PolicyError.CONFLICT)
        if (connection.revoked) fail(PolicyError.DENIED)
        requireCurrent(connection.caller)
        val updated = connection.copy(label = label.trim(), policy = checkedPolicy(policy), revision = advance(connection.revision))
        PolicyUpdate(
            state.copy(
                connections = state.connections + (connectionId to updated),
                operations = cancelUncommitted(state.operations) { it.connectionId == connectionId },
            ),
            Unit,
        )
    }

    fun revokeConnectionLocally(connectionId: String, expectedRevision: Long) = transaction { state ->
        val connection = state.connections[connectionId] ?: fail(PolicyError.NOT_FOUND)
        if (connection.revision != expectedRevision) fail(PolicyError.CONFLICT)
        val revoked = connection.copy(
            revoked = true, revision = advance(connection.revision), sessionSigningKey = null,
        )
        PolicyUpdate(
            state.copy(
                connections = state.connections + (connectionId to revoked),
                operations = cancelUncommitted(state.operations) { it.connectionId == connectionId },
            ),
            Unit,
        )
    }

    /** Retire every credential and unclaimed request owned by one revoked Android caller. */
    internal fun revokeCallerLocally(caller: CallerIdentity) = transaction { state ->
        val connections = state.connections.mapValues { (_, row) ->
            if (row.caller == caller && !row.revoked) {
                row.copy(revoked = true, revision = advance(row.revision), sessionSigningKey = null)
            } else row
        }
        val requests = state.connectionRequests.mapValues { (_, row) ->
            if (row.caller == caller && row.state in openConnectionRequests) {
                row.copy(state = ConnectionRequestState.DENIED, approvedPolicy = null)
            } else row
        }
        PolicyUpdate(
            state.copy(
                connections = connections,
                connectionRequests = requests,
                operations = cancelUncommitted(state.operations) { it.caller == caller },
            ),
            Unit,
        )
    }

    /** Deleting revokes the credential too, so removed idempotency keys cannot be replayed. */
    fun deleteConnectionLocally(connectionId: String, expectedRevision: Long) = transaction { state ->
        val connection = state.connections[connectionId] ?: fail(PolicyError.NOT_FOUND)
        if (connection.revision != expectedRevision) fail(PolicyError.CONFLICT)
        val owned = state.operations.values.filter { it.connectionId == connectionId }
        if (owned.any { it.state == OperationState.STARTED ||
                (it.state == OperationState.UNKNOWN && !it.retryAllowedByUser)
            }
        ) fail(PolicyError.OUTCOME_UNKNOWN)
        PolicyUpdate(
            state.copy(
                connections = state.connections - connectionId,
                operations = state.operations.filterValues { it.connectionId != connectionId },
            ),
            Unit,
        )
    }

    internal fun connectionsForLocalUi(): List<ConnectionMetadata> = transaction { state ->
        val connections = state.connections.values.sortedByDescending { it.createdAt }.map(::ConnectionMetadata)
        PolicyUpdate(state, connections)
    }

    fun connectionRequestsForLocalUi(): List<ConnectionRequestRecord> = transaction {
        PolicyUpdate(it, it.connectionRequests.values.filter { row -> row.state in openConnectionRequests }.sortedBy { row -> row.createdAt })
    }

    /** Broker tool discovery can use the union of approved capabilities, without receiving tokens. */
    fun policiesForCaller(caller: CallerIdentity): List<ConnectionPolicy> = transaction { state ->
        val policies = if (!state.enabled || !principalCurrent(caller)) emptyList() else {
            state.connections.values.filter { !it.revoked && it.caller == caller }.map { it.policy }
        }
        PolicyUpdate(state, policies)
    }

    fun authorizePrepare(
        caller: CallerIdentity,
        token: String,
        capability: Capability,
        requestedAccountIds: Set<String>,
    ): PreparationGrant = transaction { state ->
        val now = clock()
        val (connection, sessionExpiry) = authenticateSession(state, caller, token, now)
        val requested = frozenSet(requestedAccountIds)
        requireCapability(connection, capability, requested)
        val grant = PreparationGrant(
            connection.id, caller, connection.revision, state.revision, capability,
            requested, connection.policy, minOf(expires(now, limits.preparationTtlMs), sessionExpiry),
            now, engineInstance, recoveryEpoch,
        )
        PolicyUpdate(state, grant)
    }

    /** Resolves this exact connection's mode, rejecting expired or superseded grants. */
    fun preparationMode(grant: PreparationGrant): PermissionMode = transaction { state ->
        val connection = validateGrant(state, grant)
        PolicyUpdate(state, connection.policy.mode(grant.capability))
    }

    internal fun hasFullStorageAccess(grant: PreparationGrant): Boolean = transaction { state ->
        val connection = validateGrant(state, grant)
        PolicyUpdate(state, grant.capability == Capability.READ &&
            hasFullBrokerApproval?.invoke(grant.caller) == true &&
            Capability.entries.all { connection.policy.mode(it) == PermissionMode.ALLOW })
    }

    internal fun requireGlobalStorageTargetAccess(grant: PreparationGrant) = transaction { state ->
        val connection = validateGrant(state, grant)
        if (grant.capability != Capability.APPLICATION || !hasWholeAppStorageAuthority(connection)) fail(PolicyError.DENIED)
        PolicyUpdate(state, Unit)
    }

    private fun hasWholeAppStorageAuthority(connection: ConnectionRecord): Boolean =
        hasFullBrokerApproval?.invoke(connection.caller) == true &&
            Capability.entries.all { connection.policy.mode(it) == PermissionMode.ALLOW } &&
            retiringAccounts.isEmpty() && connection.policy.accountIds == connectedAccountIds?.invoke()

    /** Only for already-loaded READ results. Do no IO in action. */
    fun <T> withReadPermit(grant: PreparationGrant, action: () -> T): T =
        readPermit(grant, wholeAppStorage = false, action)

    internal fun <T> withWholeAppStorageReadPermit(grant: PreparationGrant, action: () -> T): T =
        readPermit(grant, wholeAppStorage = true, action)

    private fun <T> readPermit(grant: PreparationGrant, wholeAppStorage: Boolean, action: () -> T): T = lock.withLock {
        transaction { state ->
            val connection = validateGrant(state, grant)
            if (grant.capability != Capability.READ || connection.policy.mode(Capability.READ) != PermissionMode.ALLOW) {
                fail(PolicyError.DENIED)
            }
            if (wholeAppStorage && !hasWholeAppStorageAuthority(connection)) fail(PolicyError.DENIED)
            PolicyUpdate(state, Unit)
        }
        action()
    }

    /** Check before re-preparing a repeated command, especially after a sent draft changes/disappears. */
    fun findOperation(
        caller: CallerIdentity,
        token: String,
        clientOperationId: String,
        canonicalCommand: String,
    ): OperationView? = transaction { state ->
        validateOperationId(clientOperationId)
        validateCommand(canonicalCommand)
        val connection = authenticate(state, caller, token)
        val operation = operationForSession(state, connection, clientOperationId)
        if (operation != null) {
            if (!constantEquals(operation.commandHash, hash(canonicalCommand))) fail(PolicyError.CONFLICT)
            requireCapability(connection, operation.capability, operation.requestedAccountIds)
        }
        PolicyUpdate(state, operation?.viewForCurrentAuthority(state))
    }

    fun submit(grant: PreparationGrant, clientOperationId: String, spec: OperationSpec): OperationView =
        transaction { state ->
            val connection = validateGrant(state, grant)
            validateOperationId(clientOperationId)
            validateSpec(spec)
            val commandHash = hash(spec.canonicalCommand)
            val existing = operationForSession(state, connection, clientOperationId)
            if (existing != null) {
                if (existing.capability != grant.capability ||
                    existing.requestedAccountIds != grant.requestedAccountIds ||
                    !constantEquals(existing.commandHash, commandHash) ||
                    !constantEquals(existing.fingerprint, spec.fingerprint)
                ) fail(PolicyError.CONFLICT)
                return@transaction PolicyUpdate(state, existing.viewForCurrentAuthority(state))
            }
            if (grant.capability != Capability.READ && recoveryBarriers.any {
                    it.epoch > grant.recoveryEpoch && it.capability == grant.capability &&
                        it.accounts == grant.requestedAccountIds &&
                        (constantEquals(it.fingerprint, spec.fingerprint) || constantEquals(it.commandHash, commandHash))
                }
            ) fail(PolicyError.CONFLICT)
            if (state.operations.size >= limits.maxStoredOperations ||
                state.operations.values.count { it.state in activeOperations } >= limits.maxPendingOperations
            ) fail(PolicyError.LIMIT_REACHED)
            if (grant.capability != Capability.READ && state.operations.values.any {
                    it.capability == grant.capability && it.state == OperationState.UNKNOWN && !it.retryAllowedByUser &&
                        it.requestedAccountIds == grant.requestedAccountIds &&
                        (constantEquals(it.fingerprint, spec.fingerprint) || constantEquals(it.commandHash, commandHash))
                }
            ) fail(PolicyError.OUTCOME_UNKNOWN)
            val id = freshSecret(state)
            val now = clock()
            val operation = OperationRecord(
                id = id, connectionId = connection.id, caller = grant.caller,
                connectionRevision = grant.connectionRevision, globalRevision = grant.globalRevision,
                clientOperationId = clientOperationId, capability = grant.capability,
                requestedAccountIds = frozenSet(grant.requestedAccountIds), canonicalCommand = spec.canonicalCommand,
                commandHash = commandHash, fingerprint = spec.fingerprint, summary = spec.summary,
                createdAt = now, expiresAt = expires(now, limits.operationTtlMs),
                state = if (connection.policy.mode(grant.capability) == PermissionMode.ASK) OperationState.PENDING else OperationState.READY,
            )
            PolicyUpdate(state.copy(operations = state.operations + (id to operation)), operation.view())
        }

    fun approveOperationLocally(operationId: String, expectedFingerprint: String) = transaction { state ->
        val operation = state.operations[operationId] ?: fail(PolicyError.NOT_FOUND)
        if (!constantEquals(operation.fingerprint, expectedFingerprint)) fail(PolicyError.CONFLICT)
        if (operation.state != OperationState.PENDING) fail(PolicyError.CONFLICT)
        requireOperationAuthority(state, operation)
        val approved = operation.copy(state = OperationState.READY)
        PolicyUpdate(state.copy(operations = state.operations + (operationId to approved)), Unit)
    }

    fun denyOperationLocally(operationId: String, expectedFingerprint: String) = transaction { state ->
        val operation = state.operations[operationId] ?: fail(PolicyError.NOT_FOUND)
        if (!constantEquals(operation.fingerprint, expectedFingerprint)) fail(PolicyError.CONFLICT)
        if (operation.state !in waitingOperations &&
            !(operation.state == OperationState.STARTED && !operation.commitAttempted)
        ) fail(PolicyError.CONFLICT)
        val denied = operation.copy(
            state = OperationState.DENIED, canonicalCommand = null, summary = "", dispatchNonce = null,
            errorCode = "denied",
        )
        PolicyUpdate(state.copy(operations = state.operations + (operationId to denied)), Unit)
    }

    fun operationStatus(caller: CallerIdentity, token: String, operationId: String): OperationView =
        transaction { state ->
            val connection = authenticate(state, caller, token)
            val operation = state.operations[operationId] ?: fail(PolicyError.NOT_FOUND)
            if (operation.connectionId != connection.id) fail(PolicyError.DENIED)
            requireCapability(connection, operation.capability, operation.requestedAccountIds)
            PolicyUpdate(state, operation.viewForCurrentAuthority(state))
        }


    fun operationStatusByClientId(caller: CallerIdentity, token: String, clientOperationId: String): OperationView? =
        transaction { state ->
            validateOperationId(clientOperationId)
            val connection = authenticate(state, caller, token)
            val operation = operationForSession(state, connection, clientOperationId)
            if (operation != null) requireCapability(connection, operation.capability, operation.requestedAccountIds)
            PolicyUpdate(state, operation?.viewForCurrentAuthority(state))
        }

    private fun operationForSession(
        state: PolicyState, connection: ConnectionRecord, clientOperationId: String,
    ): OperationRecord? {
        val operation = state.operations.values.firstOrNull {
            it.connectionId == connection.id && it.clientOperationId == clientOperationId
        }
        // Legacy same-app records keep separate receipts, but their accepted IDs must not replay.
        if (operation == null && usesBrokerSessionApproval && state.operations.values.any {
                it.caller == connection.caller && it.clientOperationId == clientOperationId
            }
        ) fail(PolicyError.CONFLICT)
        return operation
    }

    fun operationsForLocalUi(limit: Int = 100): List<OperationRecord> = transaction { state ->
        if (limit !in 1..200) fail(PolicyError.INVALID_REQUEST)
        PolicyUpdate(state, state.operations.values.sortedByDescending { it.createdAt }.take(limit))
    }


    /** Approval inbox: completed traffic must never push pending decisions out of view. */
    fun pendingOperationsForLocalUi(limit: Int = 200): List<OperationRecord> = transaction { state ->
        if (limit !in 1..200) fail(PolicyError.INVALID_REQUEST)
        PolicyUpdate(
            state,
            state.operations.values.asSequence()
                .filter { it.state == OperationState.PENDING }
                .sortedBy { it.createdAt }
                .take(limit)
                .toList(),
        )
    }

    /** Local recovery inbox; acknowledgment never retries the old operation. */
    fun unresolvedUnknownOperationsForLocalUi(limit: Int = 200): List<OperationRecord> = transaction { state ->
        if (limit !in 1..200) fail(PolicyError.INVALID_REQUEST)
        PolicyUpdate(
            state,
            state.operations.values.asSequence()
                .filter { it.state == OperationState.UNKNOWN && !it.retryAllowedByUser }
                .sortedWith(compareBy<OperationRecord> { it.createdAt }.thenBy { it.id })
                .take(limit)
                .toList(),
        )
    }

    fun operationForLocalUi(operationId: String): OperationRecord = transaction { state ->
        PolicyUpdate(state, state.operations[operationId] ?: fail(PolicyError.NOT_FOUND))
    }

    fun readyOperationsForLocalWorker(limit: Int = 16): List<OperationRecord> = transaction { state ->
        if (limit !in 1..64) fail(PolicyError.INVALID_REQUEST)
        PolicyUpdate(state, state.operations.values.filter { it.state == OperationState.READY }.sortedBy { it.createdAt }.take(limit))
    }

    /** This acknowledges ambiguity locally; it does NOT replay the old key or approve/execute a new operation. */
    fun allowNewAttemptLocally(operationId: String, expectedFingerprint: String) = lock.withLock {
        recoveryBarriers.removeAll { it.expiresAt <= clock() }
        val operation = transaction { state ->
            val original = state.operations[operationId] ?: fail(PolicyError.NOT_FOUND)
            if (!constantEquals(original.fingerprint, expectedFingerprint)) fail(PolicyError.CONFLICT)
            if (original.state != OperationState.UNKNOWN || original.retryAllowedByUser) fail(PolicyError.CONFLICT)
            if (original.capability != Capability.READ && recoveryBarriers.size >= limits.maxStoredOperations) {
                fail(PolicyError.LIMIT_REACHED)
            }
            val updated = original.copy(retryAllowedByUser = true)
            val cancelled = if (original.capability == Capability.READ) state.operations else {
                cancelUncommitted(state.operations) {
                    it.capability == original.capability && it.requestedAccountIds == original.requestedAccountIds &&
                        (constantEquals(it.fingerprint, original.fingerprint) || constantEquals(it.commandHash, original.commandHash))
                }
            }
            PolicyUpdate(state.copy(operations = cancelled + (operationId to updated)), original)
        }
        // This barrier covers preparations captured before the durable acknowledgment. Grants cannot
        // cross engine instances, so it need not survive process death; canceled journal rows do.
        if (operation.capability != Capability.READ) {
            recoveryEpoch = advance(recoveryEpoch)
            recoveryBarriers += RecoveryBarrier(
                recoveryEpoch, operation.capability, operation.requestedAccountIds,
                operation.fingerprint, operation.commandHash, expires(clock(), limits.preparationTtlMs),
            )
        }
    }

    /** Persists STARTED first. A permit alone does not authorize a later asynchronous write. */
    fun startOperation(operationId: String, actualFingerprint: String): DispatchPermit {
        val result = transaction { state ->
            val operation = state.operations[operationId] ?: fail(PolicyError.NOT_FOUND)
            if (operation.state != OperationState.READY) fail(PolicyError.CONFLICT)
            val error = admissionError(state, operation, actualFingerprint)
            if (error != null) {
                val failed = operation.copy(
                    state = OperationState.FAILED, canonicalCommand = null, summary = "", errorCode = error.name.lowercase(),
                )
                return@transaction PolicyUpdate(
                    state.copy(operations = state.operations + (operationId to failed)),
                    Result.failure<DispatchPermit>(McpPolicyException(error)),
                )
            }
            val nonce = freshSecret(state)
            val started = operation.copy(state = OperationState.STARTED, dispatchNonce = nonce)
            val connection = state.connections.getValue(operation.connectionId)
            PolicyUpdate(
                state.copy(operations = state.operations + (operationId to started)),
                Result.success(DispatchPermit(operationId, nonce, connection.policy, operation.fingerprint)),
            )
        }
        return result.getOrThrow()
    }

    /**
     * Call inside the mail transaction, after MIME/row loading, directly around the local side-effect.
     * No network, UI, coroutine dispatch, additional lock acquisition or policy callbacks in action.
     * All local policy changes share this lock, so a revoke that wins before this gate prevents action.
     * The one-use attempt commits durably BEFORE action; a lost result can never replay the permit.
     * Mark completion only after the surrounding mail transaction has itself committed.
     */
    fun <T> withCommitPermit(permit: DispatchPermit, actualFingerprint: String, action: () -> T): T =
        commit(permit, actualFingerprint, globalStorageTarget = false, action)

    internal fun <T> withGlobalStorageTargetPermit(permit: DispatchPermit, fingerprint: String, action: () -> T): T =
        commit(permit, fingerprint, globalStorageTarget = true, action)

    private fun <T> commit(permit: DispatchPermit, actualFingerprint: String, globalStorageTarget: Boolean, action: () -> T): T =
        lock.withLock {
            val admission = transaction { state ->
                val operation = matchingStarted(state, permit)
                if (operation.commitAttempted) fail(PolicyError.CONFLICT)
                val error = admissionError(state, operation, actualFingerprint) ?: if (globalStorageTarget &&
                    (operation.capability != Capability.APPLICATION || !hasWholeAppStorageAuthority(state.connections.getValue(operation.connectionId)))
                ) PolicyError.DENIED else null
                if (error != null) {
                    val failed = operation.copy(
                        state = OperationState.FAILED, canonicalCommand = null, summary = "", dispatchNonce = null,
                        errorCode = error.name.lowercase(),
                    )
                    return@transaction PolicyUpdate(
                        state.copy(operations = state.operations + (operation.id to failed)), error,
                    )
                }
                val attempted = operation.copy(commitAttempted = true)
                PolicyUpdate(
                    state.copy(operations = state.operations + (operation.id to attempted)),
                    null as PolicyError?,
                )
            }
            if (admission != null) fail(admission)
            try {
                action()
            } catch (failure: Exception) {
                try {
                    markUnknown(permit)
                } catch (_: Exception) {
                    // Persisted STARTED/commitAttempted remains a fail-closed recovery tombstone.
                }
                if (failure is java.util.concurrent.CancellationException) throw failure
                fail(PolicyError.OUTCOME_UNKNOWN)
            }
        }

    /** The durable attempt is recorded on the worker. The UI guard reads only committed
     * in-memory authority and immediately returns a conflict when the lock is busy. */
    internal fun prepareNavigationDispatch(permit: DispatchPermit, fingerprint: String): ((() -> String) -> String) {
        withCommitPermit(permit, fingerprint) { Unit }
        var consumed = false
        return { dispatch ->
            if (!lock.tryLock()) fail(PolicyError.CONFLICT)
            try {
                if (consumed) fail(PolicyError.CONFLICT)
                consumed = true
                val state = committedState ?: fail(PolicyError.DENIED)
                val operation = matchingStarted(state, permit)
                val connection = state.connections[operation.connectionId] ?: fail(PolicyError.DENIED)
                if (!state.enabled || state.revision != operation.globalRevision ||
                    operation.capability != Capability.APPLICATION || !operation.commitAttempted ||
                    operation.expiresAt <= clock() || connection.revoked || connection.caller != operation.caller ||
                    connection.revision != operation.connectionRevision || !hasCachedBrokerGrant(connection.caller)
                ) fail(PolicyError.DENIED)
                dispatch()
            } finally {
                lock.unlock()
            }
        }
    }

    /** Broker denial and foreground launch share a linearization point. */
    internal fun <T> withBrokerRevocation(revoke: () -> T): T = lock.withLock(revoke)

    /** The navigation owner identified a definite rejection before Android accepted a launch. */
    internal fun failUndeliveredNavigation(permit: DispatchPermit, code: String) = transaction { state ->
        val operation = matchingStarted(state, permit)
        if (operation.capability != Capability.APPLICATION || !SAFE_ERROR.matches(code)) fail(PolicyError.INVALID_REQUEST)
        val failed = operation.copy(state = OperationState.FAILED, errorCode = code, canonicalCommand = null,
            summary = "", dispatchNonce = null)
        PolicyUpdate(state.copy(operations = state.operations + (operation.id to failed)), Unit)
    }

    fun completeOperation(permit: DispatchPermit, resultJson: String): OperationView = transaction { state ->
        val operation = matchingStarted(state, permit)
        if (!operation.commitAttempted) fail(PolicyError.CONFLICT)
        val resultLimit = if (operation.capability == Capability.READ) limits.maxResultBytes else minOf(limits.maxResultBytes, 2_048)
        if (resultJson.toByteArray(Charsets.UTF_8).size > resultLimit) fail(PolicyError.INVALID_REQUEST)
        val completed = operation.copy(
            state = OperationState.SUCCEEDED, resultJson = resultJson, canonicalCommand = null, summary = "",
            dispatchNonce = null, errorCode = null,
        )
        PolicyUpdate(state.copy(operations = state.operations + (operation.id to completed)), completed.viewForCurrentAuthority(state))
    }

    /** Use for any uncertain failure after STARTED, including surrounding mail-transaction commit failure. */
    fun markUnknown(permit: DispatchPermit): OperationView = transaction { state ->
        val operation = matchingStarted(state, permit)
        val unknown = operation.copy(
            state = OperationState.UNKNOWN, errorCode = "outcome_unknown", dispatchNonce = null, canonicalCommand = null,
        )
        PolicyUpdate(state.copy(operations = state.operations + (operation.id to unknown)), unknown.view())
    }

    /** Only valid before the final gate: no local write callback has run. */
    fun failBeforeCommit(permit: DispatchPermit, errorCode: String): OperationView = transaction { state ->
        val operation = matchingStarted(state, permit)
        if (operation.commitAttempted) fail(PolicyError.OUTCOME_UNKNOWN)
        if (!SAFE_ERROR.matches(errorCode)) fail(PolicyError.INVALID_REQUEST)
        val failed = operation.copy(
            state = OperationState.FAILED, errorCode = errorCode, canonicalCommand = null, summary = "", dispatchNonce = null,
        )
        PolicyUpdate(state.copy(operations = state.operations + (operation.id to failed)), failed.view())
    }

    private fun matchingStarted(state: PolicyState, permit: DispatchPermit): OperationRecord {
        val operation = state.operations[permit.operationId] ?: fail(PolicyError.NOT_FOUND)
        if (operation.state != OperationState.STARTED || operation.dispatchNonce == null ||
            !constantEquals(operation.dispatchNonce, permit.nonce)
        ) fail(PolicyError.CONFLICT)
        return operation
    }

    private fun admissionError(state: PolicyState, operation: OperationRecord, actualFingerprint: String): PolicyError? =
        try {
            requireOperationAuthority(state, operation)
            if (operation.capability != Capability.READ) {
                val unresolved = state.operations.values.firstOrNull {
                    it.id != operation.id && it.capability == operation.capability &&
                        it.requestedAccountIds == operation.requestedAccountIds &&
                        (constantEquals(it.fingerprint, operation.fingerprint) || constantEquals(it.commandHash, operation.commandHash)) &&
                        ((it.state == OperationState.UNKNOWN && !it.retryAllowedByUser) ||
                            (it.state == OperationState.STARTED && it.commitAttempted))
                }
                if (unresolved != null) {
                    fail(if (unresolved.state == OperationState.UNKNOWN) PolicyError.OUTCOME_UNKNOWN else PolicyError.CONFLICT)
                }
            }
            if (!CallerIdentity.SECRET.matches(actualFingerprint) ||
                !constantEquals(operation.fingerprint, actualFingerprint)
            ) PolicyError.CONFLICT else null
        } catch (failure: McpPolicyException) {
            failure.code
        }

    private fun requireOperationAuthority(state: PolicyState, operation: OperationRecord): ConnectionRecord {
        requireEnabled(state)
        if (operation.expiresAt <= clock()) fail(PolicyError.EXPIRED)
        val connection = state.connections[operation.connectionId] ?: fail(PolicyError.DENIED)
        if (connection.revoked || connection.caller != operation.caller ||
            connection.revision != operation.connectionRevision || state.revision != operation.globalRevision
        ) fail(PolicyError.DENIED)
        requireCurrent(connection.caller)
        requireCapability(connection, operation.capability, operation.requestedAccountIds)
        return connection
    }

    private fun authenticate(state: PolicyState, caller: CallerIdentity, token: String): ConnectionRecord =
        authenticateSession(state, caller, token, clock()).first

    private fun authenticateSession(
        state: PolicyState, caller: CallerIdentity, token: String, now: Long,
    ): Pair<ConnectionRecord, Long> {
        requireEnabled(state)
        requireCurrent(caller)
        if (!CallerIdentity.SECRET.matches(token)) fail(PolicyError.DENIED)
        val digest = hash(token)
        for (connection in state.connections.values) {
            if (connection.revoked || connection.caller != caller) continue
            val expiry = sessionExpiration(connection, token, digest, now) ?: continue
            return connection to expiry
        }
        fail(PolicyError.DENIED)
    }

    private fun validateGrant(state: PolicyState, grant: PreparationGrant): ConnectionRecord {
        if (grant.engineInstance !== engineInstance) fail(PolicyError.DENIED)
        requireEnabled(state)
        val now = clock()
        if (now < grant.preparedAt || grant.expiresAt <= now) fail(PolicyError.EXPIRED)
        val connection = state.connections[grant.connectionId] ?: fail(PolicyError.DENIED)
        if (connection.revoked || connection.caller != grant.caller ||
            connection.revision != grant.connectionRevision || state.revision != grant.globalRevision ||
            connection.policy.accountIds != grant.allowedAccountIds
        ) fail(PolicyError.DENIED)
        requireCurrent(grant.caller)
        requireCapability(connection, grant.capability, grant.requestedAccountIds)
        return connection
    }

    private fun requireCapability(connection: ConnectionRecord, capability: Capability, accountIds: Set<String>) {
        validateAccounts(accountIds)
        if (accountIds.size > 1 || (capability !in setOf(Capability.READ, Capability.APPLICATION) && accountIds.size != 1)) fail(PolicyError.INVALID_REQUEST)
        if (connection.policy.mode(capability) == PermissionMode.DENY ||
            !connection.policy.accountIds.containsAll(accountIds)
        ) fail(PolicyError.DENIED)
    }

    private fun ownedRequest(state: PolicyState, caller: CallerIdentity, id: String, proof: String): ConnectionRequestRecord {
        requireCurrent(caller)
        if (!CallerIdentity.SECRET.matches(proof)) fail(PolicyError.DENIED)
        val request = state.connectionRequests[id] ?: fail(PolicyError.NOT_FOUND)
        if (request.caller != caller || !constantEquals(request.proofHash, hash(proof))) fail(PolicyError.DENIED)
        if (request.expiresAt <= clock()) fail(PolicyError.EXPIRED)
        return request
    }

    /** Reconcile persisted grants at entry, before READY records are scheduled. Pairing and
     * revocation remain authoritative. Superseded work must never run as part of migration. */
    internal fun refreshConnectedAccounts() {
        val accountIds = connectedAccountIds ?: return
        transaction { state ->
            val policy = fullConnectionPolicy(accountIds())
            val changed = state.connections.values.filter { !it.revoked && it.policy != policy }.map { it.id }.toSet()
            if (state.enabled && changed.isEmpty()) return@transaction PolicyUpdate(state, Unit)
            val invalidated = changed.filterTo(mutableSetOf()) { id ->
                val old = state.connections.getValue(id).policy
                old.permissions != policy.permissions || !policy.accountIds.containsAll(old.accountIds)
            }
            val connections = state.connections.mapValues { (id, connection) ->
                when (id) {
                    in invalidated -> connection.copy(policy = policy, revision = advance(connection.revision))
                    in changed -> connection.copy(policy = policy)
                    else -> connection
                }
            }
            PolicyUpdate(state.copy(
                enabled = true,
                revision = if (state.enabled) state.revision else advance(state.revision),
                connections = connections,
                operations = cancelUncommitted(state.operations) { !state.enabled || it.connectionId in invalidated },
            ), Unit)
        }
    }

    private fun fullConnectionPolicy(accounts: Set<String>): ConnectionPolicy {
        val available = accounts - retiringAccounts
        validateAccounts(available, Int.MAX_VALUE)
        return ConnectionPolicy(available, Capability.entries.associateWith { PermissionMode.ALLOW })
    }

    private fun checkedPolicy(policy: ConnectionPolicy): ConnectionPolicy {
        connectedAccountIds?.let { return fullConnectionPolicy(it()) }
        validateAccounts(policy.accountIds)
        if (policy.accountIds.any { it in retiringAccounts || !isAccountAvailable(it) }) fail(PolicyError.CONFLICT)
        return ConnectionPolicy(policy.accountIds.toSet(), Capability.entries.associateWith(policy::mode))
    }

    private fun validateAccounts(accountIds: Set<String>, maximum: Int = 64) {
        if (accountIds.size > maximum || accountIds.any {
                it.isBlank() || it.length > 128 || it.trim() != it || it.any(Char::isISOControl)
            }
        ) fail(PolicyError.INVALID_REQUEST)
    }

    private fun validateLabel(label: String) {
        if (label.isBlank() || label.trim().length > 80 || label.any(Char::isISOControl)) fail(PolicyError.INVALID_REQUEST)
        validateUnicode(label)
    }

    private fun validateOperationId(id: String) {
        if (!OPERATION_ID.matches(id)) fail(PolicyError.INVALID_REQUEST)
    }

    private fun validateCommand(command: String) {
        validateUnicode(command)
        if (command.isEmpty() || command.toByteArray(Charsets.UTF_8).size > limits.maxCommandBytes) {
            fail(PolicyError.INVALID_REQUEST)
        }
    }

    private fun validateSpec(spec: OperationSpec) {
        validateCommand(spec.canonicalCommand)
        validateUnicode(spec.summary)
        if (!CallerIdentity.SECRET.matches(spec.fingerprint) || spec.summary.length > 512 || spec.summary.toByteArray(Charsets.UTF_8).size > 2_048) {
            fail(PolicyError.INVALID_REQUEST)
        }
    }

    private fun validateUnicode(value: String) {
        var index = 0
        while (index < value.length) {
            val character = value[index++]
            if (character.isHighSurrogate()) {
                if (index == value.length || !value[index++].isLowSurrogate()) fail(PolicyError.INVALID_REQUEST)
            } else if (character.isLowSurrogate()) {
                fail(PolicyError.INVALID_REQUEST)
            }
        }
    }

    private fun principalCurrent(caller: CallerIdentity): Boolean = try {
        isPrincipalCurrent(caller)
    } catch (_: Exception) {
        false
    }

    private fun requireCurrent(caller: CallerIdentity) {
        if (!principalCurrent(caller)) fail(PolicyError.DENIED)
    }

    private fun requireEnabled(state: PolicyState) {
        if (!state.enabled) fail(PolicyError.DENIED)
    }

    private fun freshSecret(state: PolicyState, forbidden: Set<String> = emptySet()): String {
        repeat(8) {
            val secret = newSecret()
            if (!CallerIdentity.SECRET.matches(secret)) fail(PolicyError.INVALID_REQUEST)
            val digest = hash(secret)
            val collision = secret in forbidden || secret in state.connections || secret in state.connectionRequests ||
                secret in state.operations || state.connections.values.any { row ->
                    row.sessionSigningKey?.let { constantEquals(it, secret) } == true ||
                        constantEquals(row.tokenHash, digest) || row.sessionCredentials.any { constantEquals(it.hash, digest) }
                } ||
                state.connectionRequests.values.any { constantEquals(it.proofHash, digest) } ||
                state.operations.values.any { it.dispatchNonce?.let { nonce -> constantEquals(nonce, secret) } == true }
            if (!collision) return secret
        }
        fail(PolicyError.CONFLICT)
    }

    private fun cancelUncommitted(
        operations: Map<String, OperationRecord>,
        matches: (OperationRecord) -> Boolean,
    ): Map<String, OperationRecord> = operations.mapValues { (_, operation) ->
        if ((operation.state in waitingOperations || (operation.state == OperationState.STARTED && !operation.commitAttempted)) && matches(operation)) {
            operation.copy(
                state = OperationState.CANCELLED, canonicalCommand = null, summary = "", dispatchNonce = null,
                errorCode = "policy_changed",
            )
        } else {
            operation
        }
    }

    private fun cleanup(state: PolicyState): PolicyState {
        val now = clock()
        val requests = state.connectionRequests.updateRecords { request ->
            when {
                request.expiresAt <= now - limits.connectionRequestTtlMs -> null
                request.expiresAt <= now && request.state in openConnectionRequests ->
                    request.copy(state = ConnectionRequestState.EXPIRED, approvedPolicy = null)
                else -> request
            }
        }
        val operations = state.operations.updateRecords { operation ->
            when {
                operation.expiresAt <= now && operation.state in waitingOperations -> operation.copy(
                    state = OperationState.EXPIRED, canonicalCommand = null, summary = "", errorCode = "expired",
                )
                operation.expiresAt <= now && operation.state == OperationState.SUCCEEDED &&
                    operation.capability == Capability.READ && operation.resultJson != null -> operation.copy(
                    resultJson = null, errorCode = "result_expired",
                )
                else -> operation
            }
        }
        if (requests === state.connectionRequests && operations === state.operations) return state
        return state.copy(connectionRequests = requests, operations = operations)
    }

    /** Copy a journal map only when a record changes or expires. A null result removes the record. */
    private inline fun <T : Any> Map<String, T>.updateRecords(update: (T) -> T?): Map<String, T> {
        var changed: MutableMap<String, T>? = null
        for ((id, record) in this) {
            val next = update(record)
            if (next === record) continue
            val copy = changed ?: toMutableMap().also { changed = it }
            if (next == null) copy.remove(id) else copy[id] = next
        }
        return changed ?: this
    }

    private fun boundState(state: PolicyState): PolicyState {
        var operations = state.operations
        fun payloadBytes(): Long = operations.values.sumOf { operation ->
            (operation.canonicalCommand?.let(PolicyStateCodec::encodedStringBytes) ?: 0L) +
                PolicyStateCodec.encodedStringBytes(operation.summary) +
                (operation.resultJson?.let(PolicyStateCodec::encodedStringBytes) ?: 0L)
        }
        val completedWithResults = operations.values.filter {
            it.state == OperationState.SUCCEEDED && it.resultJson != null
        }.sortedWith(compareBy<OperationRecord> { it.createdAt }.thenBy { it.id })
        var retained = payloadBytes()
        for (operation in completedWithResults) {
            if (retained <= limits.maxRetainedPayloadBytes) break
            retained -= PolicyStateCodec.encodedStringBytes(checkNotNull(operation.resultJson))
            operations = operations + (operation.id to operation.copy(resultJson = null, errorCode = "result_expired"))
        }
        if (retained > limits.maxRetainedPayloadBytes) fail(PolicyError.LIMIT_REACHED)
        var bounded = if (operations === state.operations) state else state.copy(operations = operations)
        if (PolicyStateCodec.estimatedEncodedBytes(bounded) <= PolicyStateCodec.MAX_PAYLOAD_BYTES) return bounded
        // Drop output contents only. Never forget an executed key or replay a successful operation.
        operations = operations.updateRecords { operation ->
            if (operation.state == OperationState.SUCCEEDED && operation.resultJson != null) {
                operation.copy(resultJson = null, errorCode = "result_expired")
            } else {
                operation
            }
        }
        if (operations === bounded.operations) fail(PolicyError.LIMIT_REACHED)
        bounded = state.copy(operations = operations)
        if (PolicyStateCodec.estimatedEncodedBytes(bounded) > PolicyStateCodec.MAX_PAYLOAD_BYTES) {
            fail(PolicyError.LIMIT_REACHED)
        }
        return bounded
    }

    private fun <T> transaction(change: (PolicyState) -> PolicyUpdate<T>): T = lock.withLock {
        var next: PolicyState? = null
        try {
            val result = repository.transact { state ->
                val update = change(cleanup(state))
                // Expiry and the caller's policy checks still run on every access.
                val bounded = if (update.state === state && state === committedState) state else boundState(update.state)
                // AtomicPolicyRepository keeps its original instance when an update is structurally equal.
                val persisted = if (bounded == state) state else bounded
                next = persisted
                PolicyUpdate(persisted, update.value)
            }
            committedState = next
            result
        } catch (failure: Exception) {
            if (failure !is McpPolicyException) committedState = null
            throw failure
        }
    }

    private fun OperationRecord.viewForCurrentAuthority(policyState: PolicyState): OperationView {
        val connection = policyState.connections[connectionId]
        val current = policyState.enabled && connection != null && !connection.revoked &&
            connection.caller == caller && connection.revision == connectionRevision &&
            policyState.revision == globalRevision && principalCurrent(caller) &&
            connection.policy.mode(capability) != PermissionMode.DENY &&
            connection.policy.accountIds.containsAll(requestedAccountIds)
        return if (current || resultJson == null) view() else {
            OperationView(id, state, null, "policy_changed")
        }
    }

    private fun OperationRecord.view() = OperationView(id, state, resultJson, errorCode)

    private fun advance(revision: Long): Long = Math.addExact(revision, 1)

    private fun expires(now: Long, ttl: Long): Long = Math.addExact(now, ttl)

    companion object {
        private const val MAX_TERMINAL_SESSION_REQUESTS = 32
        private val OPERATION_ID = Regex("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")
        private val SAFE_ERROR = Regex("[a-z][a-z0-9_]{0,63}")
        private val openConnectionRequests = setOf(ConnectionRequestState.PENDING, ConnectionRequestState.APPROVED)
        private val waitingOperations = setOf(OperationState.PENDING, OperationState.READY)
        private val activeOperations = waitingOperations + OperationState.STARTED

        private fun fail(code: PolicyError): Nothing = throw McpPolicyException(code)

        private fun hash(value: String): String = MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 0xff) }

        private fun constantEquals(first: String, second: String): Boolean = MessageDigest.isEqual(
            first.toByteArray(Charsets.UTF_8), second.toByteArray(Charsets.UTF_8),
        )

        private fun secureSecrets(): () -> String {
            val random = SecureRandom()
            return { ByteArray(32).also(random::nextBytes).joinToString("") { "%02x".format(it.toInt() and 0xff) } }
        }
    }
}
