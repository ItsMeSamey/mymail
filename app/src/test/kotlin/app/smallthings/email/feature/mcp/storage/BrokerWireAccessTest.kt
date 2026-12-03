package app.smallthings.email.feature.mcp.storage

import app.smallthings.email.feature.mcp.policy.CallerIdentity
import app.smallthings.email.feature.mcp.policy.Capability
import app.smallthings.email.feature.mcp.policy.ClaimedConnection
import app.smallthings.email.feature.mcp.policy.ConnectionPolicy
import app.smallthings.email.feature.mcp.policy.ConnectionRequestState
import app.smallthings.email.feature.mcp.policy.McpPolicyEngine
import app.smallthings.email.feature.mcp.policy.McpPolicyException
import app.smallthings.email.feature.mcp.policy.OperationSpec
import app.smallthings.email.feature.mcp.policy.OperationState
import app.smallthings.email.feature.mcp.policy.PolicyError
import app.smallthings.email.feature.mcp.policy.PolicyLimits
import app.smallthings.email.feature.mcp.policy.PolicyRepository
import app.smallthings.email.feature.mcp.policy.PolicyState
import app.smallthings.email.feature.mcp.policy.PolicyStateCodec
import app.smallthings.email.feature.mcp.policy.PolicyUpdate
import app.smallthings.email.feature.mcp.protocol.McpJson
import assertk.assertThat
import assertk.assertions.isEqualTo
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrokerWireAccessTest {
    @Test
    fun `legacy roots seed wire history and preserve full access scope`() {
        for (revision in listOf(null, 90L)) {
            val fixture = Fixture()
            val bootstrap = fixture.caller(0)
            val full = fixture.caller(1)
            val revoked = fixture.caller(2)
            val approvedBootstrap = fixture.caller(3)
            val rows = listOf(
                legacyRow(bootstrap, 3),
                legacyRow(approvedBootstrap, 4),
                legacyRow(full, 5) + ("full_access" to true),
                legacyRow(revoked, 7) + ("allowed" to false),
            )
            val legacy = mapOf<String, Any?>("grants" to rows)
            fixture.persistence.value = if (revision == null) legacy else legacy + ("revision" to revision)
            val oldSession = fixture.connectWithLegacyApproval(approvedBootstrap)
            fixture.restart()

            assertTrue(fixture.brokers.allowed(bootstrap))
            assertFalse(fixture.brokers.hasFullAccess(bootstrap))
            assertFalse(fixture.policy.hasSessionApproval(bootstrap))
            assertTrue(fixture.brokers.hasFullAccess(full))
            assertTrue(fixture.policy.hasSessionApproval(full))
            assertEquals(BrokerWireHistory(), fixture.legacyAwareHistory(bootstrap))
            assertEquals(
                BrokerWireHistory(issued = 1, approved = 1),
                fixture.legacyAwareHistory(full),
            )
            assertEquals(BrokerWireHistory(), fixture.legacyAwareHistory(revoked))

            assertTrue(fixture.policy.hasSessionApproval(approvedBootstrap))
            assertFalse(fixture.brokers.hasFullAccess(approvedBootstrap))
            assertEquals(
                BrokerWireHistory(issued = 1, approved = 1),
                fixture.legacyAwareHistory(approvedBootstrap),
            )
            fixture.policy.authorizePrepare(approvedBootstrap, oldSession.token, Capability.READ, setOf(ACCOUNT))

            val ticket = fixture.issueConsent(bootstrap)
            assertEquals(1L, ticket.revision)
            val upgraded = fixture.brokers.approve(ticket.nonce)
            assertEquals((revision ?: 7L) + 1, upgraded.revision)
            fixture.restart()
            assertTrue(fixture.policy.hasSessionApproval(bootstrap))
            assertEquals(BrokerWireHistory(issued = 1, approved = 1), fixture.brokers.history(bootstrap))
            assertEquals(BrokerWireHistory(issued = 1, approved = 1), fixture.brokers.history(approvedBootstrap))
            assertEquals(BrokerWireHistory(), fixture.brokers.history(revoked))
        }
    }

    @Test
    fun `seeing an app creates no consent until local review and old offers cannot be reused`() {
        val fixture = Fixture()
        val caller = fixture.caller(0)
        assertTrue(fixture.brokers.observe(caller))
        assertFalse(fixture.brokers.observe(caller))
        val choice = fixture.brokers.availableForLocalUi().single()
        assertNull(fixture.brokers.consent(choice.selector))
        assertTrue(fixture.brokers.pendingForLocalUi().isEmpty())
        assertEquals(BrokerWireHistory(), fixture.brokers.history(caller))
        assertNull(fixture.persistence.value)

        fixture.revoke(caller, 0)
        assertTrue(fixture.brokers.availableForLocalUi().isEmpty())
        expectPolicy(PolicyError.EXPIRED) { fixture.brokers.reviewAvailable(choice, "Synthetic broker") }
        assertTrue(fixture.brokers.observe(caller))
        val replacement = fixture.brokers.availableForLocalUi().single()
        assertFalse(choice.selector == replacement.selector)
        val ticket = fixture.brokers.reviewAvailable(replacement, "Synthetic broker")
        assertEquals(1L, ticket.revision)
        assertTrue(fixture.brokers.availableForLocalUi().isEmpty())
        expectPolicy(PolicyError.EXPIRED) { fixture.brokers.reviewAvailable(replacement, "Synthetic broker") }
        assertEquals(BrokerWireHistory(issued = 1), fixture.brokers.history(caller))
        fixture.brokers.deny(ticket.nonce)
        fixture.restart()
        assertTrue(fixture.brokers.pendingForLocalUi().isEmpty())
        assertFalse(fixture.policy.hasSessionApproval(caller))
        assertEquals(BrokerWireHistory(issued = 1), fixture.brokers.history(caller))
    }

    @Test
    fun `cutoffs cover old pending tickets while delayed duplicates preserve a newer approval`() {
        val fixture = Fixture()
        val caller = fixture.caller(0)
        val first = fixture.issueConsent(caller)
        fixture.brokers.approve(first.nonce)
        val staged = fixture.request(caller)
        assertEquals(staged.nonce, fixture.request(caller).nonce)
        assertEquals(first.revision + 1, staged.revision)
        val oldIntent = fixture.issueConsent(caller)
        assertEquals(staged.revision + 1, oldIntent.revision)
        assertNull(fixture.brokers.consent(staged.nonce))
        val pending = fixture.issueConsent(caller)
        assertEquals(oldIntent.revision + 1, pending.revision)
        assertFalse(oldIntent.nonce == pending.nonce)
        assertNull(fixture.brokers.consent(oldIntent.nonce))
        expectPolicy(PolicyError.EXPIRED) { fixture.brokers.approve(oldIntent.nonce) }

        fixture.revoke(caller, oldIntent.revision)
        assertEquals(pending.nonce, fixture.brokers.consent(pending.nonce)?.nonce)
        assertFalse(fixture.policy.hasSessionApproval(caller))
        fixture.revoke(caller, pending.revision)
        assertNull(fixture.brokers.consent(pending.nonce))
        expectPolicy(PolicyError.EXPIRED) { fixture.brokers.approve(pending.nonce) }

        fixture.restart()
        val abandoned = fixture.issueConsent(caller)
        assertEquals(pending.revision + 1, abandoned.revision)
        fixture.brokers.deny(abandoned.nonce)
        val renewed = fixture.issueConsent(caller)
        fixture.brokers.approve(renewed.nonce)
        fixture.restart()
        fixture.revoke(caller, abandoned.revision)
        fixture.revoke(caller, abandoned.revision)
        assertEquals(
            BrokerWireHistory(
                issued = renewed.revision, revokedThrough = abandoned.revision, approved = renewed.revision,
            ),
            fixture.brokers.history(caller),
        )
        assertTrue(fixture.policy.hasSessionApproval(caller))
    }

    @Test
    fun `failed issuance approval and cutoff leave the preceding committed history on restart`() {
        val fixture = Fixture()
        val caller = fixture.caller(0)
        fixture.persistence.failWrites = true
        expectFailure<McpStorageException> { fixture.issueConsent(caller) }
        assertTrue(fixture.brokers.pendingForLocalUi().isEmpty())

        fixture.restart()
        assertEquals(BrokerWireHistory(), fixture.brokers.history(caller))
        val ticket = fixture.issueConsent(caller)
        fixture.persistence.failWrites = true
        expectFailure<McpStorageException> { fixture.brokers.approve(ticket.nonce) }
        expectFailure<McpStorageException> { fixture.brokers.allowed(caller) }

        fixture.restart()
        assertFalse(fixture.brokers.allowed(caller))
        assertEquals(BrokerWireHistory(issued = ticket.revision), fixture.brokers.history(caller))
        val approved = fixture.issueConsent(caller)
        fixture.brokers.approve(approved.nonce)
        fixture.persistence.failWrites = true
        expectFailure<McpStorageException> { fixture.revoke(caller, approved.revision) }
        expectFailure<McpStorageException> { fixture.brokers.history(caller) }

        fixture.restart()
        assertTrue(fixture.brokers.allowed(caller))
        assertEquals(
            BrokerWireHistory(issued = approved.revision, approved = approved.revision),
            fixture.brokers.history(caller),
        )
    }

    @Test
    fun `restarting can finish interrupted policy cleanup before admitting replacement approval`() {
        val fixture = Fixture()
        val caller = fixture.caller(0)
        val first = fixture.issueConsent(caller)
        fixture.brokers.approve(first.nonce)
        val original = fixture.connect(caller)
        val queued = fixture.submit(caller, original, "unstarted")

        fixture.journal.failWrites = true
        expectFailure<IOException> { fixture.revoke(caller, first.revision) }
        assertFalse(fixture.brokers.allowed(caller))
        assertEquals(first.revision, fixture.brokers.history(caller).cleanupPendingFor)

        fixture.restart()
        val replacement = fixture.issueConsent(caller)
        expectPolicy(PolicyError.CONFLICT) { fixture.brokers.approve(replacement.nonce) }
        fixture.revoke(caller, first.revision)
        assertEquals(0L, fixture.brokers.history(caller).cleanupPendingFor)
        assertEquals(OperationState.CANCELLED, fixture.policy.operationForLocalUi(queued).state)
        fixture.brokers.approve(replacement.nonce)

        fixture.restart()
        val current = fixture.connect(caller)
        assertFalse(original.connectionId == current.connectionId)
        expectPolicy(PolicyError.DENIED) {
            fixture.policy.authorizePrepare(caller, original.token, Capability.READ, setOf(ACCOUNT))
        }
    }

    @Test
    fun `a persisted cleanup marker survives a failed final broker write`() {
        val fixture = Fixture()
        val caller = fixture.caller(0)
        val ticket = fixture.issueConsent(caller)
        fixture.brokers.approve(ticket.nonce)
        val session = fixture.connect(caller)
        val queued = fixture.submit(caller, session, "cleanup")

        fixture.policy.withBrokerRevocation {
            fixture.brokers.revokeThrough(caller, ticket.revision)
            fixture.persistence.failWrites = true
            expectFailure<McpStorageException> { fixture.policy.retireBrokerSessions(fixture.brokers, caller) }
        }
        assertEquals(OperationState.CANCELLED, fixture.policy.operationForLocalUi(queued).state)

        fixture.restart()
        assertEquals(ticket.revision, fixture.brokers.history(caller).cleanupPendingFor)
        fixture.revoke(caller, ticket.revision)
        fixture.restart()
        assertEquals(0L, fixture.brokers.history(caller).cleanupPendingFor)
        assertFalse(fixture.policy.hasSessionApproval(caller))
    }

    @Test
    fun `history capacity survives reload and the projected journal fits its durable parser`() {
        val fixture = Fixture()
        val signers = List(8) { it.toString().repeat(64) }
        val label = "\u0000".repeat(256)
        repeat(512) { index ->
            val caller = fixture.caller(index).copy(
                packageName = "test." + index.toString().padStart(3, '0') + "a".repeat(247),
                signerDigests = signers,
                firstInstallTime = Long.MAX_VALUE,
            )
            val ticket = fixture.brokers.issueConsent(caller, label)
            if (index < 64) fixture.brokers.approve(ticket.nonce)
            else {
                fixture.brokers.deny(ticket.nonce)
                fixture.revoke(caller, ticket.revision)
            }
        }
        val payload = checkNotNull(fixture.persistence.value)
        val histories = payload.getValue("wire") as Map<*, *>
        val rows = payload.getValue("grants") as List<*>
        val projected = mapOf(
            "revision" to Long.MAX_VALUE,
            "grants" to rows.map { row ->
                val fields = (row as Map<*, *>).mapKeys { it.key as String }
                fields + mapOf("revision" to Long.MAX_VALUE, "allowed" to false, "full_access" to false)
            },
            "wire" to histories.mapValues { (_, entry) -> (entry as Map<*, *>).mapValues { Long.MAX_VALUE } },
        )
        val decodedProjection = fixture.persistence.decodeEnvelope(projected)
        assertEquals(512, (decodedProjection.getValue("wire") as Map<*, *>).size)
        assertEquals(64, (decodedProjection.getValue("grants") as List<*>).size)
        fixture.restart()
        expectPolicy(PolicyError.LIMIT_REACHED) { fixture.issueConsent(fixture.caller(512)) }
        assertEquals(64, fixture.brokers.grantsForLocalUi().size)
        val existing = fixture.brokers.grantsForLocalUi().first().caller
        assertEquals(2L, fixture.issueConsent(existing).revision)
    }

    @Test
    fun `deferred work survives restart and revocation cancels work from the previous approval`() {
        val fixture = Fixture()
        val caller = fixture.caller(0)
        val first = fixture.issueConsent(caller)
        fixture.brokers.approve(first.nonce)
        val original = fixture.connect(caller)
        val ready = fixture.submit(caller, original, "survives")
        val revoked = fixture.submit(caller, original, "retired")

        fixture.now += 65_000L
        fixture.restart()
        assertEquals(setOf(ready, revoked), fixture.policy.readyOperationsForLocalWorker().map { it.id }.toSet())
        val permit = fixture.policy.startOperation(ready, FINGERPRINT)
        var effects = 0
        fixture.policy.withCommitPermit(permit, FINGERPRINT) { effects++ }
        assertEquals(1, effects)
        assertEquals(OperationState.SUCCEEDED, fixture.policy.completeOperation(permit, "{}").state)

        fixture.revoke(caller, first.revision)
        fixture.brokers.approve(fixture.issueConsent(caller).nonce)
        fixture.restart()
        assertEquals(OperationState.CANCELLED, fixture.policy.operationForLocalUi(revoked).state)
        expectPolicy(PolicyError.CONFLICT) { fixture.policy.startOperation(revoked, FINGERPRINT) }
        assertEquals(1, effects)
        val current = fixture.connect(caller)
        assertEquals(OperationState.READY, fixture.policy.operationForLocalUi(fixture.submit(caller, current, "new")).state)
    }

    @Test
    fun `repeated revocation leaves room for a newly approved session after restart`() {
        val limits = PolicyLimits(maxConnections = 1, maxConnectionRecords = 2)
        val fixture = Fixture(limits)
        val caller = fixture.caller(0)
        val first = fixture.approve(caller)
        val retired = fixture.connect(caller)
        fixture.revoke(caller, first.revision)
        fixture.now += 2 * limits.connectionRequestTtlMs
        val second = fixture.approve(caller)
        val proof = fixture.policy.requestConnection(caller, "Second session")
        val recent = fixture.policy.claimConnection(caller, proof.requestId, proof.proof)
        fixture.revoke(caller, second.revision)
        fixture.restart()

        val third = fixture.approve(caller)
        val current = fixture.connect(caller)
        fixture.restart()

        assertThat(fixture.policy.connectionsForLocalUi().map { it.id }.toSet())
            .isEqualTo(setOf(recent.connectionId, current.connectionId))
        expectPolicy(PolicyError.ALREADY_CLAIMED) { fixture.policy.claimConnection(caller, proof.requestId, proof.proof) }
        for (old in listOf(retired, recent)) {
            expectPolicy(PolicyError.DENIED) { fixture.policy.authorizePrepare(caller, old.token, Capability.READ, setOf(ACCOUNT)) }
        }
        assertThat(fixture.brokers.history(caller))
            .isEqualTo(BrokerWireHistory(issued = third.revision, revokedThrough = second.revision, approved = third.revision))
        fixture.now += 2 * limits.connectionRequestTtlMs
        val other = fixture.caller(1)
        fixture.approve(other)
        expectPolicy(PolicyError.LIMIT_REACHED) { fixture.connect(other) }
        assertThat(fixture.policy.authorizePrepare(caller, current.token, Capability.READ, setOf(ACCOUNT)).connectionId)
            .isEqualTo(current.connectionId)
    }

    @Test
    fun `reclamation preserves operation history and retained proofs and commits with the claim`() {
        val limits = PolicyLimits(maxConnections = 1, maxConnectionRecords = 2)
        val fixture = Fixture(limits)
        val caller = fixture.caller(0)
        val first = fixture.approve(caller)
        val owner = fixture.connect(caller)
        val done = fixture.submit(caller, owner, "completed")
        val completed = fixture.policy.startOperation(done, FINGERPRINT)
        fixture.policy.withCommitPermit(completed, FINGERPRINT) { Unit }
        fixture.policy.completeOperation(completed, "{}")
        val interrupted = fixture.submit(caller, owner, "interrupted")
        val running = fixture.policy.startOperation(interrupted, FINGERPRINT)
        fixture.policy.withCommitPermit(running, FINGERPRINT) { Unit }
        fixture.restart()
        fixture.revoke(caller, first.revision)
        fixture.now += 2 * limits.connectionRequestTtlMs
        val second = fixture.approve(caller)
        val recent = fixture.connect(caller)
        fixture.revoke(caller, second.revision)
        fixture.approve(caller)
        expectPolicy(PolicyError.LIMIT_REACHED) { fixture.connect(caller) }

        fixture.now += 2 * limits.connectionRequestTtlMs
        val proof = fixture.policy.requestConnection(caller, "Replacement")
        fixture.journal.failWrites = true
        expectFailure<IOException> { fixture.policy.claimConnection(caller, proof.requestId, proof.proof) }
        fixture.restart()
        assertThat(fixture.policy.connectionRequestStatus(caller, proof.requestId, proof.proof))
            .isEqualTo(ConnectionRequestState.APPROVED)
        assertThat(fixture.policy.connectionsForLocalUi().filter { it.revoked }.map { it.id }.toSet())
            .isEqualTo(setOf(owner.connectionId, recent.connectionId))

        val replacement = fixture.policy.claimConnection(caller, proof.requestId, proof.proof)
        fixture.restart()
        assertThat(fixture.policy.connectionsForLocalUi().map { it.id }.toSet())
            .isEqualTo(setOf(owner.connectionId, replacement.connectionId))
        assertThat(fixture.policy.operationForLocalUi(done).resultJson).isEqualTo("{}")
        assertThat(fixture.policy.unresolvedUnknownOperationsForLocalUi().single().id).isEqualTo(interrupted)
        expectPolicy(PolicyError.OUTCOME_UNKNOWN) { fixture.submit(caller, replacement, "new-attempt") }
    }

    private fun legacyRow(caller: CallerIdentity, revision: Long) = mapOf(
        "caller" to mapOf(
            "uid" to caller.uid, "package" to caller.packageName,
            "installed" to caller.firstInstallTime, "signers" to caller.signerDigests,
        ),
        "label" to "Synthetic broker",
        "revision" to revision,
        "allowed" to true,
    )

    private class Fixture(private val limits: PolicyLimits = PolicyLimits()) {
        var now = 1_000_000L
        val persistence = MemoryBrokers()
        val journal = MemoryPolicy()
        private var nonce = 0L
        var brokers = newStore()
        var policy = newPolicy()

        private fun newStore() = BrokerAccessStore(
            persistence, { now }, { (++nonce).toString(16).padStart(64, '0') },
        )

        private fun newPolicy() = McpPolicyEngine(
            journal, { brokers.allowed(it) }, { now }, limits = limits,
            connectedAccountIds = { setOf(ACCOUNT) }, hasFullBrokerApproval = { brokers.hasFullAccess(it) },
        )

        fun restart() {
            persistence.failWrites = false
            brokers = newStore()
            journal.restart()
            policy = newPolicy()
        }

        fun caller(index: Int) = CallerIdentity(10_000 + index, "test.broker$index", 1, listOf("a".repeat(64)))

        fun request(caller: CallerIdentity) = brokers.request(caller, "Synthetic broker")

        fun issueConsent(caller: CallerIdentity) = brokers.issueConsent(caller, "Synthetic broker")

        fun approve(caller: CallerIdentity) = issueConsent(caller).also { brokers.approve(it.nonce) }

        fun legacyAwareHistory(caller: CallerIdentity): BrokerWireHistory = policy.withBrokerRevocation {
            policy.legacyAwareHistory(brokers, caller)
        }

        fun revoke(caller: CallerIdentity, cutoff: Long) {
            policy.withBrokerRevocation {
                val history = brokers.revokeThrough(caller, cutoff)
                if (history.cleanupPendingFor != 0L) policy.retireBrokerSessions(brokers, caller)
            }
        }

        fun connectWithLegacyApproval(caller: CallerIdentity): ClaimedConnection {
            val legacyPolicy = McpPolicyEngine(journal, { brokers.allowed(it) }, { now })
            legacyPolicy.setEnabledLocally(true, 0)
            val ticket = legacyPolicy.requestConnection(caller, "Legacy synthetic runner")
            val request = legacyPolicy.connectionRequestsForLocalUi().single()
            legacyPolicy.approveConnectionLocally(
                request.id, request.createdAt, "Legacy synthetic runner", ConnectionPolicy.proposed(setOf(ACCOUNT)),
            )
            return legacyPolicy.claimConnection(caller, ticket.requestId, ticket.proof)
        }

        fun connect(caller: CallerIdentity): ClaimedConnection {
            policy.refreshConnectedAccounts()
            val request = policy.requestConnection(caller, "Synthetic runner")
            assertTrue(request.approved)
            return policy.claimConnection(caller, request.requestId, request.proof)
        }

        fun submit(caller: CallerIdentity, connection: ClaimedConnection, id: String): String {
            val grant = policy.authorizePrepare(caller, connection.token, Capability.DRAFT_WRITE, setOf(ACCOUNT))
            return policy.submit(grant, id, OperationSpec("{}", FINGERPRINT, "Synthetic draft")).id
        }
    }

    private class MemoryBrokers : BrokerGrantPersistence {
        var value: Map<String, Any?>? = null
        var failWrites = false

        override fun read(): Map<String, Any?>? = value?.let(::decodeEnvelope)

        override fun write(value: Map<String, Any?>) {
            if (failWrites) throw IOException("synthetic broker write failure")
            this.value = value
        }

        fun decodeEnvelope(payload: Map<String, Any?>): Map<String, Any?> {
            val envelope = mapOf("format" to 1, "sha256" to "a".repeat(64), "payload" to payload)
            val decoded = McpJson.parseObject(McpJson.encode(envelope, canonical = true), 512 * 1024, 20_000)
            @Suppress("UNCHECKED_CAST")
            return decoded.getValue("payload") as Map<String, Any?>
        }
    }

    private class MemoryPolicy : PolicyRepository {
        private var state = PolicyState()
        var failWrites = false

        override fun <T> transact(change: (PolicyState) -> PolicyUpdate<T>): T {
            val update = change(state)
            if (failWrites) throw IOException("synthetic policy write failure")
            state = update.state
            return update.value
        }

        fun restart() {
            failWrites = false
            state = PolicyStateCodec.fromMap(PolicyStateCodec.toMap(state))
        }
    }

    private fun expectPolicy(code: PolicyError, action: () -> Unit) {
        assertEquals(code, expectFailure<McpPolicyException>(action).code)
    }

    private inline fun <reified T : Throwable> expectFailure(action: () -> Unit): T {
        try {
            action()
        } catch (failure: Throwable) {
            if (failure is T) return failure
            throw AssertionError("Unexpected exception type", failure)
        }
        throw AssertionError("Expected exception")
    }

    private companion object {
        const val ACCOUNT = "account"
        val FINGERPRINT = "d".repeat(64)
    }
}
