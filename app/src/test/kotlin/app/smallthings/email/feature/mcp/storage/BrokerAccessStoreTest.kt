package app.smallthings.email.feature.mcp.storage

import app.smallthings.email.feature.mcp.policy.*
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrokerAccessStoreTest {
    @Test
    fun `active capacity rejects admission and certified revoked rows reclaim it`() {
        val fixture = Fixture()
        val rows = (0 until 64).map { fixture.approve(it) }
        val next = fixture.request(64)
        expect(PolicyError.LIMIT_REACHED) { fixture.store.approve(next.nonce) }
        val revoked = fixture.store.revoke(rows.first().id, rows.first().revision)
        expect(PolicyError.LIMIT_REACHED) { fixture.store.approve(next.nonce) }
        val granted = fixture.store.approve(next.nonce, mapOf(revoked.id to revoked.revision))
        assertTrue(fixture.store.allowed(granted.caller))
        assertFalse(fixture.store.allowed(revoked.caller))
        assertEquals(64, fixture.store.grantsForLocalUi().size)
    }

    @Test
    fun `pruning rejects active or stale snapshots without granting consent`() {
        val fixture = Fixture()
        val first = fixture.approve(1)
        val ticket = fixture.request(2)
        expect(PolicyError.CONFLICT) { fixture.store.approve(ticket.nonce, mapOf(first.id to first.revision)) }
        val revoked = fixture.store.revoke(first.id, first.revision)
        expect(PolicyError.CONFLICT) { fixture.store.approve(ticket.nonce, mapOf(revoked.id to first.revision)) }
        assertFalse(fixture.store.allowed(ticket.caller))
        assertTrue(fixture.store.consent(ticket.nonce) != null)
        fixture.store.approve(ticket.nonce, mapOf(revoked.id to revoked.revision))
        assertFalse(fixture.store.allowed(first.caller))
    }

    @Test
    fun `regrant after pruning and restart cannot reuse stale revision`() {
        val fixture = Fixture()
        val original = fixture.approve(1)
        val revoked = fixture.store.revoke(original.id, original.revision)
        fixture.store.approve(fixture.request(2).nonce, mapOf(revoked.id to revoked.revision))
        fixture.restart()
        val replacement = fixture.approve(1)
        assertEquals(original.id, replacement.id)
        assertTrue(replacement.revision > revoked.revision)
        expect(PolicyError.CONFLICT) { fixture.store.revoke(replacement.id, original.revision) }
        expect(PolicyError.CONFLICT) { fixture.store.revoke(replacement.id, revoked.revision) }
        assertTrue(fixture.store.allowed(original.caller))
    }

    @Test
    fun `revoke removes pending broker consent and expiry is typed`() {
        val fixture = Fixture()
        val grant = fixture.approve(1)
        val stale = fixture.request(1)
        fixture.store.revoke(grant.id, grant.revision)
        expect(PolicyError.EXPIRED) { fixture.store.approve(stale.nonce) }
        val expiring = fixture.request(1)
        fixture.now += 10 * 60_000L
        expect(PolicyError.EXPIRED) { fixture.store.approve(expiring.nonce) }
        assertFalse(fixture.store.allowed(grant.caller))
        expect(PolicyError.NOT_FOUND) { fixture.store.revoke("absent", 1) }
    }

    @Test
    fun `pending broker capacity is typed and existing request remains stable`() {
        val fixture = Fixture()
        val ticket = fixture.request(0)
        repeat(15) { fixture.request(it + 1) }
        assertEquals(ticket.nonce, fixture.request(0).nonce)
        expect(PolicyError.LIMIT_REACHED) { fixture.request(16) }
        fixture.store.deny(ticket.nonce)
        fixture.request(16)
        assertEquals(16, fixture.store.pendingForLocalUi().size)
    }

    @Test
    fun `failed durable grant latches unavailable and never publishes authorization`() {
        val fixture = Fixture()
        val first = fixture.approve(1)
        val revoked = fixture.store.revoke(first.id, first.revision)
        val ticket = fixture.request(2)
        fixture.persistence.failWrite = true
        expectStorage { fixture.store.approve(ticket.nonce, mapOf(revoked.id to revoked.revision)) }
        expectStorage { fixture.store.allowed(ticket.caller) }
        fixture.persistence.failWrite = false
        fixture.restart()
        assertFalse(fixture.store.allowed(ticket.caller))
        assertFalse(fixture.store.allowed(first.caller))
        assertEquals(listOf(revoked), fixture.store.grantsForLocalUi())
    }

    @Test
    fun `same caller regrant consumes chosen consent and advances generation`() {
        val fixture = Fixture()
        val first = fixture.approve(1)
        val revoked = fixture.store.revoke(first.id, first.revision)
        val ticket = fixture.request(1)
        val grant = fixture.store.approve(ticket.nonce, mapOf(revoked.id to revoked.revision))
        assertTrue(grant.revision > revoked.revision)
        assertTrue(fixture.store.allowed(first.caller))
        assertEquals(null, fixture.store.consent(ticket.nonce))
        expect(PolicyError.EXPIRED) { fixture.store.approve(ticket.nonce) }
    }

    @Test
    fun `persisted generation below existing row is corruption and fails closed`() {
        val fixture = Fixture()
        fixture.approve(1)
        fixture.persistence.value = fixture.persistence.value!! + ("revision" to 0L)
        fixture.restart()
        expectStorage { fixture.store.allowed(fixture.caller(1)) }
        expectStorage { fixture.request(2) }
    }

    @Test
    fun `one approval supports concurrent sessions and reconnects across restart until revoked`() {
        val f = Fixture()
        val caller = f.caller(1)
        val other = f.caller(2)
        val replacement = caller.copy(signerDigests = listOf("b".repeat(64)))
        val journal = RestartablePolicy()
        fun engine() = McpPolicyEngine(
            journal, { f.store.allowed(it) }, { f.now },
            connectedAccountIds = { setOf("account") },
            hasFullBrokerApproval = { f.store.hasFullAccess(it) },
        ).also { it.refreshConnectedAccounts() }
        fun session(engine: McpPolicyEngine, identity: CallerIdentity): ClaimedConnection {
            val ticket = engine.requestConnection(identity, "Synthetic runner")
            assertTrue(ticket.approved)
            return engine.claimConnection(identity, ticket.requestId, ticket.proof)
        }

        var engine = engine()
        expect(PolicyError.DENIED) { engine.requestConnection(caller, "Unknown") }
        val approval = f.approve(1)
        val first = session(engine, caller)
        val second = session(engine, caller)
        val write = engine.authorizePrepare(caller, first.token, Capability.DRAFT_WRITE, setOf("account"))
        val queued = engine.submit(write, "stable-id", OperationSpec("{}", "d".repeat(64), "Synthetic"))

        f.restart()
        journal.restart()
        engine = engine()
        assertTrue(engine.hasSessionApproval(caller))
        val ticket = engine.requestConnection(caller, "Reconnected runner")
        assertTrue(ticket.approved)
        assertTrue(f.store.pendingForLocalUi().isEmpty())
        expect(PolicyError.DENIED) { engine.claimConnection(other, ticket.requestId, ticket.proof) }
        expect(PolicyError.DENIED) { engine.claimConnection(replacement, ticket.requestId, ticket.proof) }
        val reconnected = engine.claimConnection(caller, ticket.requestId, ticket.proof)
        val sessions = listOf(first, second, reconnected)
        assertTrue(sessions.all { it.connectionId == first.connectionId })
        assertEquals(sessions.size, sessions.map { it.token }.distinct().size)
        sessions.forEach {
            val read = engine.authorizePrepare(caller, it.token, Capability.READ, setOf("account"))
            assertEquals("synthetic", engine.withReadPermit(read) { "synthetic" })
        }
        assertEquals(queued.id, engine.operationStatusByClientId(caller, reconnected.token, "stable-id")?.id)

        engine.withBrokerRevocation {
            f.store.revoke(approval.id, approval.revision)
            engine.retireBrokerSessions(f.store, caller)
        }
        f.restart()
        journal.restart()
        engine = engine()
        assertFalse(engine.hasSessionApproval(caller))
        assertEquals(OperationState.CANCELLED, engine.operationForLocalUi(queued.id).state)
        expect(PolicyError.DENIED) { engine.requestConnection(caller, "Revoked") }
        sessions.forEach { session ->
            expect(PolicyError.DENIED) {
                engine.authorizePrepare(caller, session.token, Capability.READ, setOf("account"))
            }
        }
        expect(PolicyError.DENIED) { engine.requestConnection(other, "Different app") }
        f.approve(2)
        val independent = session(engine, other)
        assertFalse(first.connectionId == independent.connectionId)
        expect(PolicyError.DENIED) {
            engine.authorizePrepare(other, first.token, Capability.READ, setOf("account"))
        }
    }

    @Test
    fun `legacy bootstrap grants load without conferring full mail approval`() {
        val f = Fixture()
        val grant = f.approve(1)
        val persisted = checkNotNull(f.persistence.value)
        val legacy = (persisted.getValue("grants") as List<*>).map { (it as Map<*, *>) - "full_access" }
        f.persistence.value = persisted + ("grants" to legacy)
        f.restart()
        assertTrue(f.store.allowed(grant.caller))
        assertFalse(f.store.hasFullAccess(grant.caller))
        val engine = McpPolicyEngine(
            RestartablePolicy(), { f.store.allowed(it) }, { f.now },
            connectedAccountIds = { setOf("account") }, hasFullBrokerApproval = { f.store.hasFullAccess(it) },
        ).also { it.refreshConnectedAccounts() }
        assertFalse(engine.hasSessionApproval(grant.caller))
        expect(PolicyError.DENIED) { engine.requestConnection(grant.caller, "Legacy bootstrap only") }
    }

    @Test
    fun `lost runner tokens do not exhaust sessions or evict other runners`() {
        val f = Fixture()
        val approval = f.approve(1)
        val caller = approval.caller
        val journal = RestartablePolicy()
        fun rebuilt() = McpPolicyEngine(
            journal, { f.store.allowed(it) }, { f.now },
            connectedAccountIds = { setOf("account") }, hasFullBrokerApproval = { f.store.hasFullAccess(it) },
        ).also { it.refreshConnectedAccounts() }
        var engine = rebuilt()
        fun open(): ClaimedConnection {
            val ticket = engine.requestConnection(caller, "Synthetic runner")
            return engine.claimConnection(caller, ticket.requestId, ticket.proof)
        }
        val originalProof = engine.requestConnection(caller, "First runner")
        val first = engine.claimConnection(caller, originalProof.requestId, originalProof.proof)
        val second = open()
        val pending = engine.requestConnection(caller, "In-flight handshake")
        repeat(600) {
            f.now++
            assertEquals(first.connectionId, open().connectionId)
        }
        expect(PolicyError.NOT_FOUND) {
            engine.claimConnection(caller, originalProof.requestId, originalProof.proof)
        }
        f.restart()
        journal.restart()
        engine = rebuilt()
        val pendingSession = engine.claimConnection(caller, pending.requestId, pending.proof)
        val reconnected = open()
        val live = listOf(first, second, pendingSession, reconnected)
        assertEquals(live.size, live.map { it.token }.distinct().size)
        live.forEach { session ->
            assertEquals(first.connectionId, session.connectionId)
            val read = engine.authorizePrepare(caller, session.token, Capability.READ, setOf("account"))
            assertEquals("synthetic", engine.withReadPermit(read) { "synthetic" })
        }
        val snapshot = journal.transact { PolicyUpdate(it, it) }
        val row = snapshot.connections.getValue(first.connectionId)
        assertTrue(row.sessionCredentials.isEmpty())
        assertTrue(snapshot.connectionRequests.size <= 34)

        engine.withBrokerRevocation {
            f.store.revoke(approval.id, approval.revision)
            engine.retireBrokerSessions(f.store, caller)
        }
        f.restart()
        journal.restart()
        engine = rebuilt()
        expect(PolicyError.DENIED) { open() }
        assertTrue(journal.transact { PolicyUpdate(it, it.connections.getValue(first.connectionId).sessionSigningKey == null) })
        f.approve(1)
        val regranted = open()
        assertFalse(regranted.connectionId == first.connectionId)
        journal.restart()
        engine = rebuilt()
        live.forEach { session ->
            expect(PolicyError.DENIED) {
                engine.authorizePrepare(caller, session.token, Capability.READ, setOf("account"))
            }
        }
        engine.authorizePrepare(caller, regranted.token, Capability.READ, setOf("account"))
    }

    @Test
    fun `session expiry also fences prepared reads without shortening live siblings`() {
        val f = Fixture()
        val caller = f.approve(1).caller
        val engine = McpPolicyEngine(
            RestartablePolicy(), { f.store.allowed(it) }, { f.now },
            connectedAccountIds = { setOf("account") }, hasFullBrokerApproval = { f.store.hasFullAccess(it) },
        ).also { it.refreshConnectedAccounts() }
        fun open(): ClaimedConnection {
            val ticket = engine.requestConnection(caller, "Synthetic runner")
            return engine.claimConnection(caller, ticket.requestId, ticket.proof)
        }
        val first = open()
        f.now += 24 * 60 * 60_000L - 1
        val second = open()
        val read = engine.authorizePrepare(caller, first.token, Capability.READ, setOf("account"))
        val siblingRead = engine.authorizePrepare(caller, second.token, Capability.READ, setOf("account"))
        f.now--
        expect(PolicyError.DENIED) {
            engine.authorizePrepare(caller, second.token, Capability.READ, setOf("account"))
        }
        expect(PolicyError.EXPIRED) { engine.withReadPermit(siblingRead) { error("Read crossed backward clock") } }
        f.now += 2
        expect(PolicyError.EXPIRED) { engine.withReadPermit(read) { error("Expired read was disclosed") } }
        expect(PolicyError.DENIED) {
            engine.authorizePrepare(caller, first.token, Capability.READ, setOf("account"))
        }
        engine.authorizePrepare(caller, second.token, Capability.READ, setOf("account"))
    }

    @Test
    fun `legacy receipt scope survives journal reload and a backward clock correction`() {
        val f = Fixture()
        f.now += 3 * 24 * 60 * 60_000L
        val caller = f.approve(1).caller
        val journal = RestartablePolicy()
        val legacy = McpPolicyEngine(journal, { f.store.allowed(it) }, { f.now })
        legacy.setEnabledLocally(true, 0)
        fun legacySession(): ClaimedConnection {
            val ticket = legacy.requestConnection(caller, "Legacy")
            val row = legacy.connectionRequestsForLocalUi().single()
            legacy.approveConnectionLocally(row.id, row.createdAt, "Legacy",
                ConnectionPolicy(setOf("account"), Capability.entries.associateWith { PermissionMode.ALLOW }))
            return legacy.claimConnection(caller, ticket.requestId, ticket.proof)
        }
        val first = legacySession()
        val originalExpiry = f.now + 60 * 60_000L
        journal.transact { state ->
            val row = state.connections.getValue(first.connectionId)
            val stored = row.copy(sessionCredentials = listOf(SessionCredential(row.tokenHash, originalExpiry)))
            PolicyUpdate(state.copy(connections = state.connections + (row.id to stored)), Unit)
        }
        f.now++
        val second = legacySession()
        val prepared = legacy.authorizePrepare(caller, second.token, Capability.DRAFT_WRITE, setOf("account"))
        val spec = OperationSpec("{}", "d".repeat(64), "Synthetic legacy receipt")
        val oldReceipt = legacy.submit(prepared, "legacy-id", spec)

        f.now -= 2 * 24 * 60 * 60_000L
        journal.restart()
        fun rebuilt() = McpPolicyEngine(
            journal, { f.store.allowed(it) }, { f.now },
            connectedAccountIds = { setOf("account") }, hasFullBrokerApproval = { false },
        ).also { it.refreshConnectedAccounts() }
        var engine = rebuilt()
        assertTrue(engine.hasSessionApproval(caller))
        val ticket = engine.requestConnection(caller, "New session")
        val current = engine.claimConnection(caller, ticket.requestId, ticket.proof)
        assertEquals(first.connectionId, current.connectionId)
        journal.restart()
        engine = rebuilt()
        assertEquals(oldReceipt.id, engine.operationStatusByClientId(caller, second.token, "legacy-id")?.id)
        expect(PolicyError.CONFLICT) {
            engine.findOperation(caller, current.token, "legacy-id", spec.canonicalCommand)
        }
        val newPreparation = engine.authorizePrepare(caller, current.token, Capability.DRAFT_WRITE, setOf("account"))
        expect(PolicyError.CONFLICT) { engine.submit(newPreparation, "legacy-id", spec) }
        engine.authorizePrepare(caller, first.token, Capability.READ, setOf("account"))
        f.now = originalExpiry
        expect(PolicyError.DENIED) {
            engine.authorizePrepare(caller, first.token, Capability.READ, setOf("account"))
        }
    }

    private class RestartablePolicy : PolicyRepository {
        private var state = PolicyState()
        override fun <T> transact(change: (PolicyState) -> PolicyUpdate<T>): T {
            val update = change(state)
            state = update.state
            return update.value
        }

        fun restart() {
            state = PolicyStateCodec.fromMap(PolicyStateCodec.toMap(state))
        }
    }

    private class Fixture {
        val persistence = MemoryPersistence()
        var now = 1_000_000L
        private var nonce = 0L
        var store = createStore()
        private fun createStore() = BrokerAccessStore(
            persistence, { now }, { (++nonce).toString(16).padStart(64, '0') },
        )
        fun restart() { store = createStore() }
        fun caller(index: Int) = CallerIdentity(10000 + index, "test.broker$index", 1, listOf("a".repeat(64)))
        fun request(index: Int) = store.request(caller(index), "Broker $index")
        fun approve(index: Int) = store.approve(request(index).nonce)
    }

    private class MemoryPersistence : BrokerGrantPersistence {
        var value: Map<String, Any?>? = null
        var failWrite = false
        override fun read(): Map<String, Any?>? = value
        override fun write(value: Map<String, Any?>) {
            if (failWrite) throw IOException("synthetic durable failure")
            this.value = value
        }
    }

    private fun expect(code: PolicyError, action: () -> Unit) {
        try {
            action()
        } catch (failure: McpPolicyException) {
            assertEquals(code, failure.code)
            return
        }
        throw AssertionError("Expected policy error")
    }

    private fun expectStorage(action: () -> Unit) {
        try {
            action()
        } catch (_: McpStorageException) {
            return
        }
        throw AssertionError("Expected unavailable storage")
    }
}
