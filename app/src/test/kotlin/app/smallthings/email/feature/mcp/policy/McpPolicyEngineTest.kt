package app.smallthings.email.feature.mcp.policy

import assertk.assertThat
import assertk.assertions.isSameInstanceAs
import java.io.IOException
import java.math.BigDecimal
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class McpPolicyEngineTest {
    @Test
    fun reversibleActionsCannotAuthorizePermanentDeletion() {
        val fixture = Fixture()
        val connection = fixture.connect(ConnectionPolicy(setOf("account-a"), mapOf(
            Capability.MESSAGE_MODIFY to PermissionMode.ALLOW, Capability.TRASH to PermissionMode.ALLOW,
            Capability.PERMANENT_DELETE to PermissionMode.DENY,
        )))
        fixture.grant(connection, Capability.MESSAGE_MODIFY)
        fixture.grant(connection, Capability.TRASH)
        expect(PolicyError.DENIED) { fixture.grant(connection, Capability.PERMANENT_DELETE) }
    }

    @Test
    fun `connection claim is one time caller bound and never persists raw credentials`() {
        val fixture = Fixture()
        val ticket = fixture.engine.requestConnection(fixture.caller, "Agent")
        val createdAt = fixture.engine.connectionRequestsForLocalUi().single().createdAt
        fixture.engine.approveConnectionLocally(ticket.requestId, createdAt, "Agent", fixture.policy())
        val other = fixture.caller.copy(uid = 12346, packageName = "test.other")
        fixture.currentCallers.add(other)
        expect(PolicyError.DENIED) { fixture.engine.claimConnection(other, ticket.requestId, ticket.proof) }
        expect(PolicyError.DENIED) { fixture.engine.claimConnection(fixture.caller, ticket.requestId, "f".repeat(64)) }
        val claimed = fixture.engine.claimConnection(fixture.caller, ticket.requestId, ticket.proof)
        expect(PolicyError.ALREADY_CLAIMED) { fixture.engine.claimConnection(fixture.caller, ticket.requestId, ticket.proof) }
        val serializedFields = PolicyStateCodec.toMap(fixture.repository.state).toString()
        assertFalse(serializedFields.contains(claimed.token))
        assertFalse(serializedFields.contains(ticket.proof))
        assertEquals(setOf("account-a"), fixture.grant(claimed, Capability.READ).allowedAccountIds)
        expect(PolicyError.DENIED) {
            fixture.engine.authorizePrepare(other, claimed.token, Capability.READ, setOf("account-a"))
        }
    }

    @Test
    fun `denied send never reaches operation journal or commit`() {
        val fixture = Fixture()
        val connection = fixture.connect(fixture.policy(send = PermissionMode.DENY))
        expect(PolicyError.DENIED) { fixture.grant(connection, Capability.SEND) }
        expect(PolicyError.DENIED) { fixture.grant(connection, Capability.PERMANENT_DELETE) }
        assertTrue(fixture.repository.state.operations.isEmpty())
    }

    @Test
    fun `ask send requires local exact approval and commit permit is one use`() {
        val fixture = Fixture()
        val connection = fixture.connect()
        val submitted = fixture.submit(connection, "send-1")
        assertEquals(OperationState.PENDING, submitted.state)
        expect(PolicyError.CONFLICT) { fixture.engine.startOperation(submitted.id, FINGERPRINT) }
        expect(PolicyError.CONFLICT) { fixture.engine.approveOperationLocally(submitted.id, OTHER_FINGERPRINT) }
        fixture.engine.approveOperationLocally(submitted.id, FINGERPRINT)
        val permit = fixture.engine.startOperation(submitted.id, FINGERPRINT)
        val effects = AtomicInteger()
        fixture.engine.withCommitPermit(permit, FINGERPRINT) { effects.incrementAndGet() }
        expect(PolicyError.CONFLICT) { fixture.engine.withCommitPermit(permit, FINGERPRINT) { effects.incrementAndGet() } }
        fixture.engine.completeOperation(permit, """{"queued_id":12}""")
        assertEquals(1, effects.get())
        assertEquals(OperationState.SUCCEEDED, fixture.engine.findOperation(fixture.caller, connection.token, "send-1", COMMAND)?.state)
        assertEquals(OperationState.SUCCEEDED, fixture.engine.operationStatusByClientId(fixture.caller, connection.token, "send-1")?.state)
        expect(PolicyError.CONFLICT) {
            fixture.engine.findOperation(fixture.caller, connection.token, "send-1", """{"draft":"other"}""")
        }
    }

    @Test
    fun `changed prepared draft cannot consume approval`() {
        val fixture = Fixture()
        val connection = fixture.connect()
        val operation = fixture.submit(connection, "changed-draft")
        fixture.engine.approveOperationLocally(operation.id, FINGERPRINT)
        expect(PolicyError.CONFLICT) { fixture.engine.startOperation(operation.id, OTHER_FINGERPRINT) }
        assertEquals(OperationState.FAILED, fixture.engine.operationStatusByClientId(fixture.caller, connection.token, "changed-draft")?.state)
        assertNull(fixture.repository.state.operations.getValue(operation.id).canonicalCommand)
    }

    @Test
    fun `scope change invalidates captured preparation and pending approval`() {
        val fixture = Fixture()
        val connection = fixture.connect()
        val grant = fixture.grant(connection, Capability.SEND)
        val operation = fixture.submit(connection, "scope")
        fixture.engine.updateConnectionLocally(connection.connectionId, 0, "Agent", fixture.policy(accounts = setOf("account-b")))
        expect(PolicyError.DENIED) { fixture.engine.submit(grant, "old-grant", fixture.spec()) }
        assertEquals(OperationState.CANCELLED, fixture.engine.operationForLocalUi(operation.id).state)
        expect(PolicyError.CONFLICT) { fixture.engine.approveOperationLocally(operation.id, FINGERPRINT) }
        expect(PolicyError.DENIED) { fixture.grant(connection, Capability.READ) }
    }

    @Test
    fun `account retirement persists scope removal and preserves committed operation history`() {
        val fixture = Fixture()
        val retiring = fixture.connect(fixture.policy(accounts = setOf("account-a", "account-b"), send = PermissionMode.ALLOW))
        val unrelated = fixture.connect(fixture.policy(accounts = setOf("account-b")))
        val preparing = fixture.grant(retiring, Capability.SEND)
        val completed = fixture.submit(retiring, "committed")
        val completedPermit = fixture.engine.startOperation(completed.id, FINGERPRINT)
        fixture.engine.withCommitPermit(completedPermit, FINGERPRINT) { Unit }
        val receipt = """{"queued_id":12}"""
        fixture.engine.completeOperation(completedPermit, receipt)
        val unknown = fixture.submit(retiring, "unknown")
        val unknownPermit = fixture.engine.startOperation(unknown.id, FINGERPRINT)
        fixture.engine.withCommitPermit(unknownPermit, FINGERPRINT) { Unit }
        fixture.engine.markUnknown(unknownPermit)
        val ready = fixture.engine.submit(
            preparing, "ready", OperationSpec("{}", OTHER_FINGERPRINT, "A different draft"),
        )
        val readyPermit = fixture.engine.startOperation(ready.id, OTHER_FINGERPRINT)
        val unclaimed = fixture.engine.requestConnection(fixture.caller, "Pending Agent")
        val request = fixture.engine.connectionRequestsForLocalUi().single { it.id == unclaimed.requestId }
        fixture.engine.approveConnectionLocally(request.id, request.createdAt, request.label, fixture.policy())
        val connection = fixture.engine.connectionsForLocalUi().single { it.id == retiring.connectionId }

        fixture.engine.withAccountRetirement("account-a") {
            expect(PolicyError.CONFLICT) {
                fixture.engine.withCommitPermit(readyPermit, OTHER_FINGERPRINT) { error("Cannot admit a retired account") }
            }
            expect(PolicyError.DENIED) { fixture.engine.submit(preparing, "old-preparation", fixture.spec()) }
            val revised = fixture.engine.connectionsForLocalUi().single { it.id == retiring.connectionId }
            expect(PolicyError.CONFLICT) {
                fixture.engine.updateConnectionLocally(revised.id, revised.revision, revised.label, connection.policy)
            }
            expect(PolicyError.DENIED) {
                fixture.engine.claimConnection(fixture.caller, request.id, unclaimed.proof)
            }
        }

        // Reconstruct the persisted engine with the original account ID available again.
        fixture.repository.reload()
        fixture.engine = fixture.newEngine()
        expect(PolicyError.DENIED) { fixture.grant(retiring, Capability.READ) }
        expect(PolicyError.CONFLICT) {
            fixture.engine.updateConnectionLocally(connection.id, connection.revision, connection.label, connection.policy)
        }
        assertEquals(OperationState.CANCELLED, fixture.engine.operationForLocalUi(ready.id).state)
        assertEquals(OperationState.UNKNOWN, fixture.engine.operationForLocalUi(unknown.id).state)
        assertEquals(receipt, fixture.engine.operationForLocalUi(completed.id).resultJson)
        for (current in listOf(retiring, unrelated)) {
            val grant = fixture.engine.authorizePrepare(fixture.caller, current.token, Capability.READ, setOf("account-b"))
            assertEquals(setOf("account-b"), grant.allowedAccountIds)
        }
    }

    @Test
    fun `scope edits during account removal cannot restore the retired scope`() {
        val fixture = Fixture()
        val connection = fixture.connect()
        lateinit var edit: java.util.concurrent.FutureTask<Unit>
        fixture.engine.withAccountRetirement("account-a") {
            val revised = fixture.engine.connectionsForLocalUi().single()
            edit = java.util.concurrent.FutureTask {
                expect(PolicyError.CONFLICT) {
                    fixture.engine.updateConnectionLocally(connection.connectionId, revised.revision, revised.label, fixture.policy())
                }
                Unit
            }
            Thread(edit).start()
            edit.get(5, TimeUnit.SECONDS)
        }
        assertTrue(edit.isDone)
    }

    @Test
    fun `failed retirement persistence leaves account and policy unchanged`() {
        val fixture = Fixture()
        val connection = fixture.connect()
        fixture.repository.failWhen = { "account-a" !in it.connections.getValue(connection.connectionId).policy.accountIds }

        expectException<IOException> {
            fixture.engine.withAccountRetirement("account-a") { error("Cannot remove an account whose retirement failed") }
        }

        fixture.repository.failWhen = null
        assertEquals(setOf("account-a"), fixture.grant(connection, Capability.READ).allowedAccountIds)
        var removed = false
        fixture.engine.withAccountRetirement("account-a") { removed = true }
        assertTrue(removed)
    }

    @Test
    fun `revocation while worker waits before final gate prevents all writes`() {
        val fixture = Fixture()
        val connection = fixture.connect(fixture.policy(send = PermissionMode.ALLOW))
        val operation = fixture.submit(connection, "deferred")
        val permit = fixture.engine.startOperation(operation.id, FINGERPRINT)
        val prepared = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val effects = AtomicInteger()
        val failure = AtomicReference<Throwable?>()
        val worker = Thread {
            prepared.countDown()
            check(resume.await(5, TimeUnit.SECONDS))
            try {
                fixture.engine.withCommitPermit(permit, FINGERPRINT) { effects.incrementAndGet() }
            } catch (error: Throwable) {
                failure.set(error)
            }
        }
        worker.start()
        assertTrue(prepared.await(5, TimeUnit.SECONDS))
        fixture.engine.revokeConnectionLocally(connection.connectionId, 0)
        resume.countDown()
        worker.join(5_000)
        assertFalse(worker.isAlive)
        assertEquals(0, effects.get())
        assertTrue(failure.get() is McpPolicyException)
        assertEquals(OperationState.CANCELLED, fixture.engine.operationForLocalUi(operation.id).state)
    }

    @Test
    fun `revoke cannot interleave inside admitted local commit`() {
        val fixture = Fixture()
        val connection = fixture.connect(fixture.policy(send = PermissionMode.ALLOW))
        val operation = fixture.submit(connection, "linearized")
        val permit = fixture.engine.startOperation(operation.id, FINGERPRINT)
        val entered = CountDownLatch(1)
        val finishCommit = CountDownLatch(1)
        val revokeStarted = CountDownLatch(1)
        val revokeFinished = CountDownLatch(1)
        val effects = AtomicInteger()
        val failure = AtomicReference<Throwable?>()
        val worker = Thread {
            try {
                fixture.engine.withCommitPermit(permit, FINGERPRINT) {
                    entered.countDown()
                    check(finishCommit.await(5, TimeUnit.SECONDS))
                    effects.incrementAndGet()
                }
                fixture.engine.completeOperation(permit, """{"queued_id":13}""")
            } catch (error: Throwable) {
                failure.set(error)
            }
        }
        worker.start()
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        val revoker = Thread {
            try {
                revokeStarted.countDown()
                fixture.engine.revokeConnectionLocally(connection.connectionId, 0)
            } catch (error: Throwable) {
                failure.set(error)
            } finally {
                revokeFinished.countDown()
            }
        }
        revoker.start()
        assertTrue(revokeStarted.await(5, TimeUnit.SECONDS))
        assertFalse(revokeFinished.await(50, TimeUnit.MILLISECONDS))
        finishCommit.countDown()
        worker.join(5_000)
        revoker.join(5_000)
        assertFalse(worker.isAlive)
        assertFalse(revoker.isAlive)
        assertNull(failure.get())
        assertEquals(1, effects.get())
        assertEquals(OperationState.SUCCEEDED, fixture.engine.operationForLocalUi(operation.id).state)
        expect(PolicyError.DENIED) { fixture.engine.operationStatusByClientId(fixture.caller, connection.token, "linearized") }
    }

    @Test
    fun `failed durable attempt write prevents side effect`() {
        val fixture = Fixture()
        val connection = fixture.connect(fixture.policy(send = PermissionMode.ALLOW))
        val operation = fixture.submit(connection, "disk-failure")
        val permit = fixture.engine.startOperation(operation.id, FINGERPRINT)
        fixture.repository.failWhen = { state -> state.operations.values.any { it.commitAttempted } }
        val effects = AtomicInteger()
        expectException<IOException> {
            fixture.engine.withCommitPermit(permit, FINGERPRINT) { effects.incrementAndGet() }
        }
        assertEquals(0, effects.get())
        fixture.repository.failWhen = null
        fixture.engine = fixture.newEngine()
        assertEquals(OperationState.UNKNOWN, fixture.engine.operationStatusByClientId(fixture.caller, connection.token, "disk-failure")?.state)
    }

    @Test
    fun `crash after durable enqueue retains unknown tombstone across new ids and connections`() {
        val fixture = Fixture()
        val connection = fixture.connect(fixture.policy(send = PermissionMode.ALLOW))
        val operation = fixture.submit(connection, "first-key")
        val permit = fixture.engine.startOperation(operation.id, FINGERPRINT)
        var writes = 0
        fixture.engine.withCommitPermit(permit, FINGERPRINT) { writes++ }
        fixture.engine = fixture.newEngine()
        assertEquals(OperationState.UNKNOWN, fixture.engine.findOperation(fixture.caller, connection.token, "first-key", COMMAND)?.state)
        assertNull(fixture.engine.operationForLocalUi(operation.id).canonicalCommand)
        expect(PolicyError.OUTCOME_UNKNOWN) { fixture.submit(connection, "different-key") }
        val anotherConnection = fixture.connect(fixture.policy(send = PermissionMode.ALLOW))
        expect(PolicyError.OUTCOME_UNKNOWN) { fixture.submit(anotherConnection, "different-connection-key") }
        expect(PolicyError.CONFLICT) { fixture.engine.allowNewAttemptLocally(operation.id, OTHER_FINGERPRINT) }
        fixture.engine.allowNewAttemptLocally(operation.id, FINGERPRINT)
        assertEquals(OperationState.READY, fixture.submit(connection, "explicitly-new-key").state)
        assertEquals(OperationState.UNKNOWN, fixture.engine.findOperation(fixture.caller, connection.token, "first-key", COMMAND)?.state)
        assertEquals(1, writes)
    }

    @Test
    fun `exception after entering commit records ambiguity without exposing backend exception text`() {
        val fixture = Fixture()
        val connection = fixture.connect(fixture.policy(send = PermissionMode.ALLOW))
        val operation = fixture.submit(connection, "ambiguous")
        val permit = fixture.engine.startOperation(operation.id, FINGERPRINT)
        var writes = 0
        val failure = expect(PolicyError.OUTCOME_UNKNOWN) {
            fixture.engine.withCommitPermit(permit, FINGERPRINT) {
                writes++
                throw IOException("synthetic private message content")
            }
        }
        assertEquals("outcome_unknown", failure.message)
        assertNull(failure.cause)
        assertEquals(1, writes)
        expect(PolicyError.CONFLICT) { fixture.engine.withCommitPermit(permit, FINGERPRINT) { writes++ } }
        assertEquals(OperationState.UNKNOWN, fixture.engine.operationForLocalUi(operation.id).state)
    }

    @Test
    fun `completion cannot be recorded before final admission`() {
        val fixture = Fixture()
        val connection = fixture.connect(fixture.policy(send = PermissionMode.ALLOW))
        val operation = fixture.submit(connection, "too-early")
        val permit = fixture.engine.startOperation(operation.id, FINGERPRINT)
        expect(PolicyError.CONFLICT) { fixture.engine.completeOperation(permit, "{}") }
        fixture.engine.failBeforeCommit(permit, "draft_changed")
        assertEquals(OperationState.FAILED, fixture.engine.operationForLocalUi(operation.id).state)
    }

    @Test
    fun `allow read rechecks revocation immediately before delivery without journaling`() {
        val fixture = Fixture()
        val connection = fixture.connect()
        val grant = fixture.grant(connection, Capability.READ)
        var deliveries = 0
        fixture.engine.withReadPermit(grant) { deliveries++ }
        fixture.engine.revokeConnectionLocally(connection.connectionId, 0)
        expect(PolicyError.DENIED) { fixture.engine.withReadPermit(grant) { deliveries++ } }
        assertEquals(1, deliveries)
        assertTrue(fixture.repository.state.operations.isEmpty())
    }

    @Test
    fun `account sync requires application permission and one approved account`() {
        val fixture = Fixture()
        val readOnly = ConnectionPolicy(setOf("account-a"), mapOf(Capability.READ to PermissionMode.ALLOW))
        val session = fixture.connect(readOnly)
        val sync = app.smallthings.email.feature.mcp.tools.McpToolCodec.parse("accounts.sync",
            mapOf("account_id" to "account-a", "operation_id" to "pull", "connection_token" to session.token))
            as app.smallthings.email.feature.mcp.tools.MailCommand.Mutate
        assertEquals(Capability.APPLICATION, sync.capability)
        fixture.grant(session, Capability.READ)
        expect(PolicyError.DENIED) { fixture.engine.authorizePrepare(fixture.caller, session.token, sync.capability, sync.accountIds) }
        fixture.engine.updateConnectionLocally(session.connectionId, 0, "Agent",
            readOnly.copy(permissions = readOnly.permissions + (Capability.APPLICATION to PermissionMode.ALLOW)))
        fixture.engine.authorizePrepare(fixture.caller, session.token, sync.capability, sync.accountIds)
        expect(PolicyError.DENIED) {
            fixture.engine.authorizePrepare(fixture.caller, session.token, sync.capability, setOf("account-b"))
        }
    }

    @Test
    fun `immutable policy and preparation do not retain mutable UI collections`() {
        val fixture = Fixture()
        val accounts = mutableSetOf("account-a")
        val modes = mutableMapOf(Capability.READ to PermissionMode.ALLOW, Capability.SEND to PermissionMode.ASK)
        val policy = ConnectionPolicy(accounts, modes)
        val connection = fixture.connect(policy)
        accounts.clear()
        accounts.add("account-b")
        modes[Capability.SEND] = PermissionMode.ALLOW
        val requested = mutableSetOf("account-a")
        val grant = fixture.engine.authorizePrepare(fixture.caller, connection.token, Capability.SEND, requested)
        requested.clear()
        requested.add("account-b")
        assertEquals(setOf("account-a"), grant.allowedAccountIds)
        assertEquals(setOf("account-a"), grant.requestedAccountIds)
        assertEquals(OperationState.PENDING, fixture.engine.submit(grant, "immutable", fixture.spec()).state)
        expectException<UnsupportedOperationException> { (grant.allowedAccountIds as MutableSet<String>).add("account-c") }
    }

    @Test
    fun `stale settings revision cannot widen grants`() {
        val fixture = Fixture()
        val connection = fixture.connect()
        fixture.engine.updateConnectionLocally(connection.connectionId, 0, "Agent", fixture.policy(send = PermissionMode.DENY))
        expect(PolicyError.CONFLICT) {
            fixture.engine.updateConnectionLocally(connection.connectionId, 0, "Agent", fixture.policy(send = PermissionMode.ALLOW))
        }
        expect(PolicyError.DENIED) { fixture.grant(connection, Capability.SEND) }
        val global = fixture.engine.globalPolicyForLocalUi()
        fixture.engine.setEnabledLocally(false, global.revision)
        expect(PolicyError.CONFLICT) { fixture.engine.setEnabledLocally(true, global.revision) }
        assertFalse(fixture.engine.isEnabled())
    }

    @Test
    fun `global disable invalidates queued permit even after later enable`() {
        val fixture = Fixture()
        val connection = fixture.connect(fixture.policy(send = PermissionMode.ALLOW))
        val operation = fixture.submit(connection, "global")
        val permit = fixture.engine.startOperation(operation.id, FINGERPRINT)
        fixture.engine.setEnabledLocally(false, fixture.engine.globalPolicyForLocalUi().revision)
        fixture.engine.setEnabledLocally(true, fixture.engine.globalPolicyForLocalUi().revision)
        var writes = 0
        expect(PolicyError.CONFLICT) { fixture.engine.withCommitPermit(permit, FINGERPRINT) { writes++ } }
        assertEquals(0, writes)
        assertEquals(OperationState.CANCELLED, fixture.engine.operationForLocalUi(operation.id).state)
    }

    @Test
    fun `expiry and installed caller replacement prevent deferred authorization`() {
        val fixture = Fixture()
        val connection = fixture.connect()
        val operation = fixture.submit(connection, "expire")
        fixture.now += 10 * 60_000L + 1
        assertEquals(OperationState.EXPIRED, fixture.engine.operationStatusByClientId(fixture.caller, connection.token, "expire")?.state)
        expect(PolicyError.CONFLICT) { fixture.engine.approveOperationLocally(operation.id, FINGERPRINT) }
        val replacement = fixture.caller.copy(firstInstallTime = fixture.caller.firstInstallTime + 1)
        fixture.currentCallers.clear()
        fixture.currentCallers.add(replacement)
        expect(PolicyError.DENIED) { fixture.grant(connection, Capability.READ) }
        expect(PolicyError.DENIED) {
            fixture.engine.authorizePrepare(replacement, connection.token, Capability.READ, setOf("account-a"))
        }
    }

    @Test
    fun `client operation ids are isolated between connections`() {
        val fixture = Fixture()
        val one = fixture.connect()
        val two = fixture.connect()
        val first = fixture.submit(one, "same-client-key")
        assertNull(fixture.engine.operationStatusByClientId(fixture.caller, two.token, "same-client-key"))
        expect(PolicyError.DENIED) { fixture.engine.operationStatus(fixture.caller, two.token, first.id) }
        val second = fixture.submit(two, "same-client-key")
        assertFalse(first.id == second.id)
    }

    @Test
    fun `unchanged reads reuse the bounds admitted for the current journal instance`() {
        val fixture = Fixture()
        val connection = fixture.connect()
        val submitted = fixture.submit(connection, "history")
        fixture.engine.denyOperationLocally(submitted.id, FINGERPRINT)
        val template = fixture.repository.state.operations.getValue(submitted.id)
        var historyAccountVisits = 0
        val accounts = object : AbstractSet<String>() {
            override val size = template.requestedAccountIds.size
            override fun iterator(): Iterator<String> {
                historyAccountVisits++
                return template.requestedAccountIds.iterator()
            }
        }
        val history = (1..24).associate { index ->
            val id = index.toString(16).padStart(64, '0')
            id to template.copy(id = id, clientOperationId = "history-$index", requestedAccountIds = accounts)
        }
        val initial = fixture.repository.state.copy(operations = history)
        val repository = MemoryRepository(initial)
        val engine = McpPolicyEngine(repository, { true }, clock = { fixture.now })

        assertTrue(historyAccountVisits > 0)
        assertThat(repository.state).isSameInstanceAs(initial)
        historyAccountVisits = 0
        repeat(3) { engine.globalPolicyForLocalUi() }
        assertEquals(0, historyAccountVisits)
        assertThat(repository.state).isSameInstanceAs(initial)

        repository.state = initial.copy()
        engine.globalPolicyForLocalUi()
        assertTrue(historyAccountVisits > 0)
        historyAccountVisits = 0
        repository.failWhen = { true }
        expectException<IOException> { engine.globalPolicyForLocalUi() }
        repository.failWhen = null
        engine.globalPolicyForLocalUi()
        assertTrue(historyAccountVisits > 0)
    }

    @Test
    fun `unchanged reads still persist clock driven expiry and prune requests`() {
        val fixture = Fixture()
        val connection = fixture.connect()
        val request = fixture.engine.requestConnection(fixture.caller, "Waiting")
        val pending = fixture.submit(connection, "waiting")
        val read = fixture.engine.submit(
            fixture.grant(connection, Capability.READ), "read", OperationSpec(COMMAND, FINGERPRINT, "Read"),
        )
        val permit = fixture.engine.startOperation(read.id, FINGERPRINT)
        fixture.engine.withCommitPermit(permit, FINGERPRINT) { Unit }
        fixture.engine.completeOperation(permit, "{}")

        val beforeExpiry = fixture.repository.state
        fixture.engine.globalPolicyForLocalUi()
        assertThat(fixture.repository.state).isSameInstanceAs(beforeExpiry)
        fixture.now += fixture.limits.operationTtlMs
        fixture.repository.failWhen = { it.operations.getValue(pending.id).state == OperationState.EXPIRED }
        expectException<IOException> { fixture.engine.globalPolicyForLocalUi() }
        assertThat(fixture.repository.state).isSameInstanceAs(beforeExpiry)
        fixture.repository.failWhen = null
        fixture.engine.globalPolicyForLocalUi()
        val expired = fixture.repository.state
        assertEquals(OperationState.EXPIRED, expired.operations.getValue(pending.id).state)
        assertEquals("result_expired", expired.operations.getValue(read.id).errorCode)
        assertNull(expired.operations.getValue(read.id).resultJson)
        assertEquals(ConnectionRequestState.EXPIRED, expired.connectionRequests.getValue(request.requestId).state)
        fixture.now += fixture.limits.connectionRequestTtlMs
        fixture.engine.globalPolicyForLocalUi()
        assertTrue(fixture.repository.state.connectionRequests.isEmpty())
        assertEquals(2, fixture.repository.state.operations.size)
    }

    @Test
    fun `terminal output eviction preserves successful idempotency tombstone`() {
        val fixture = Fixture(
            PolicyLimits(maxCommandBytes = 128, maxResultBytes = 256, maxRetainedPayloadBytes = 384),
        )
        val connection = fixture.connect()
        fun completeRead(key: String): String {
            val grant = fixture.grant(connection, Capability.READ)
            val operation = fixture.engine.submit(grant, key, fixture.spec())
            val permit = fixture.engine.startOperation(operation.id, FINGERPRINT)
            fixture.engine.withCommitPermit(permit, FINGERPRINT) { Unit }
            fixture.engine.completeOperation(permit, "{\"body\":\"" + "x".repeat(180) + "\"}")
            return operation.id
        }
        val first = completeRead("read-1")
        val second = completeRead("read-2")
        val expired = fixture.engine.operationStatus(fixture.caller, connection.token, first)
        assertEquals(OperationState.SUCCEEDED, expired.state)
        assertNull(expired.resultJson)
        assertEquals("result_expired", expired.errorCode)
        assertNotNull(fixture.engine.operationStatus(fixture.caller, connection.token, second).resultJson)
        assertEquals(2, fixture.repository.state.operations.size)
        assertEquals(OperationState.SUCCEEDED, fixture.engine.findOperation(fixture.caller, connection.token, "read-1", COMMAND)?.state)
    }

    @Test
    fun `full journal rejects new writes instead of evicting old execution keys`() {
        val fixture = Fixture(PolicyLimits(maxStoredOperations = 1))
        val connection = fixture.connect(fixture.policy(send = PermissionMode.ALLOW))
        val first = fixture.submit(connection, "retained")
        val permit = fixture.engine.startOperation(first.id, FINGERPRINT)
        fixture.engine.withCommitPermit(permit, FINGERPRINT) { Unit }
        fixture.engine.completeOperation(permit, "{}")
        expect(PolicyError.LIMIT_REACHED) { fixture.submit(connection, "new") }
        assertEquals(OperationState.SUCCEEDED, fixture.engine.findOperation(fixture.caller, connection.token, "retained", COMMAND)?.state)
    }

    @Test
    fun `journal codec round trips authority and rejects malformed formats and duplicated executions`() {
        val fixture = Fixture()
        val connection = fixture.connect()
        val operation = fixture.submit(connection, "persisted")
        val encoded = PolicyStateCodec.toMap(fixture.repository.state)
        assertEquals(fixture.repository.state, PolicyStateCodec.fromMap(encoded))
        expectException<IllegalStateException> { PolicyStateCodec.fromMap(encoded + ("format" to BigDecimal("1.5"))) }
        val operations = encoded.getValue("operations") as List<*>
        expectException<IllegalStateException> { PolicyStateCodec.fromMap(encoded + ("operations" to (operations + operations))) }
        assertEquals(OperationState.PENDING, fixture.engine.operationForLocalUi(operation.id).state)
        assertTrue(PolicyStateCodec.estimatedEncodedBytes(fixture.repository.state) < PolicyStateCodec.MAX_JOURNAL_BYTES)
    }

    @Test
    fun `already ready duplicate is quarantined when earlier operation becomes unknown`() {
        val fixture = Fixture()
        val connection = fixture.connect(fixture.policy(send = PermissionMode.ALLOW))
        val first = fixture.submit(connection, "earlier")
        val second = fixture.submit(connection, "already-ready")
        val permit = fixture.engine.startOperation(first.id, FINGERPRINT)
        var effects = 0
        fixture.engine.withCommitPermit(permit, FINGERPRINT) { effects++ }
        fixture.engine.markUnknown(permit) // For example, the enclosing mail commit acknowledgement failed.
        expect(PolicyError.OUTCOME_UNKNOWN) { fixture.engine.startOperation(second.id, FINGERPRINT) }
        assertEquals(1, effects)
        assertEquals(OperationState.FAILED, fixture.engine.operationForLocalUi(second.id).state)
    }

    @Test
    fun `already started duplicate is quarantined at final gate after earlier ambiguity`() {
        val fixture = Fixture()
        val one = fixture.connect(fixture.policy(send = PermissionMode.ALLOW))
        val two = fixture.connect(fixture.policy(send = PermissionMode.ALLOW))
        val first = fixture.submit(one, "earlier")
        val second = fixture.submit(two, "already-started")
        val firstPermit = fixture.engine.startOperation(first.id, FINGERPRINT)
        val secondPermit = fixture.engine.startOperation(second.id, FINGERPRINT)
        var effects = 0
        fixture.engine.withCommitPermit(firstPermit, FINGERPRINT) { effects++ }
        fixture.engine.markUnknown(firstPermit)
        expect(PolicyError.OUTCOME_UNKNOWN) {
            fixture.engine.withCommitPermit(secondPermit, FINGERPRINT) { effects++ }
        }
        assertEquals(1, effects)
        assertEquals(OperationState.FAILED, fixture.engine.operationForLocalUi(second.id).state)
    }

    @Test
    fun `in flight committed attempt blocks a prestarted duplicate until outcome is known`() {
        val fixture = Fixture()
        val connection = fixture.connect(fixture.policy(send = PermissionMode.ALLOW))
        val first = fixture.submit(connection, "in-flight")
        val second = fixture.submit(connection, "prestarted")
        val firstPermit = fixture.engine.startOperation(first.id, FINGERPRINT)
        val secondPermit = fixture.engine.startOperation(second.id, FINGERPRINT)
        var effects = 0
        fixture.engine.withCommitPermit(firstPermit, FINGERPRINT) { effects++ }
        expect(PolicyError.CONFLICT) {
            fixture.engine.withCommitPermit(secondPermit, FINGERPRINT) { effects++ }
        }
        fixture.engine.completeOperation(firstPermit, "{}")
        assertEquals(1, effects)
    }

    @Test
    fun `actual snapshot change at final gate never calls local write`() {
        val fixture = Fixture()
        val connection = fixture.connect(fixture.policy(send = PermissionMode.ALLOW))
        val operation = fixture.submit(connection, "changed-after-start")
        val permit = fixture.engine.startOperation(operation.id, FINGERPRINT)
        var effects = 0
        expect(PolicyError.CONFLICT) {
            fixture.engine.withCommitPermit(permit, OTHER_FINGERPRINT) { effects++ }
        }
        assertEquals(0, effects)
        assertEquals(OperationState.FAILED, fixture.engine.operationForLocalUi(operation.id).state)
    }


    @Test
    fun `completed read contents are not replayed after permission revision changes`() {
        val fixture = Fixture()
        val connection = fixture.connect()
        val operation = fixture.engine.submit(fixture.grant(connection, Capability.READ), "old-read", fixture.spec())
        val permit = fixture.engine.startOperation(operation.id, FINGERPRINT)
        fixture.engine.withCommitPermit(permit, FINGERPRINT) { Unit }
        fixture.engine.completeOperation(permit, """{"body":"synthetic private body"}""")
        val policy = fixture.policy().let { it.copy(permissions = it.permissions + (Capability.READ to PermissionMode.ASK)) }
        fixture.engine.updateConnectionLocally(connection.connectionId, 0, "Agent", policy)
        val status = fixture.engine.operationStatusByClientId(fixture.caller, connection.token, "old-read")
        assertEquals(OperationState.SUCCEEDED, status?.state)
        assertNull(status?.resultJson)
        assertEquals("policy_changed", status?.errorCode)
        assertNull(fixture.engine.findOperation(fixture.caller, connection.token, "old-read", COMMAND)?.resultJson)
        assertEquals(1, fixture.repository.state.operations.size)
    }

    @Test
    fun `deferred read completion cannot disclose body after permission denial`() {
        val fixture = Fixture()
        val connection = fixture.connect()
        val operation = fixture.engine.submit(fixture.grant(connection, Capability.READ), "delayed-read", fixture.spec())
        val permit = fixture.engine.startOperation(operation.id, FINGERPRINT)
        fixture.engine.withCommitPermit(permit, FINGERPRINT) { Unit }
        val policy = fixture.policy().let { it.copy(permissions = it.permissions + (Capability.READ to PermissionMode.DENY)) }
        fixture.engine.updateConnectionLocally(connection.connectionId, 0, "Agent", policy)
        val completed = fixture.engine.completeOperation(permit, """{"body":"synthetic private body"}""")
        assertEquals(OperationState.SUCCEEDED, completed.state)
        assertNull(completed.resultJson)
        assertEquals("policy_changed", completed.errorCode)
        expect(PolicyError.DENIED) {
            fixture.engine.operationStatusByClientId(fixture.caller, connection.token, "delayed-read")
        }
    }


    @Test
    fun `changed generated fingerprint cannot evade unknown semantic command quarantine`() {
        val fixture = Fixture()
        val connection = fixture.connect(fixture.policy(send = PermissionMode.ALLOW))
        val first = fixture.submit(connection, "first-semantic")
        val permit = fixture.engine.startOperation(first.id, FINGERPRINT)
        fixture.engine.withCommitPermit(permit, FINGERPRINT) { Unit }
        fixture.engine.markUnknown(permit)
        expect(PolicyError.OUTCOME_UNKNOWN) {
            fixture.engine.submit(
                fixture.grant(connection, Capability.SEND), "regenerated",
                OperationSpec(COMMAND, OTHER_FINGERPRINT, "Same send with regenerated headers"),
            )
        }
    }

    @Test
    fun `prestarted regenerated fingerprint cannot race identical semantic command`() {
        val fixture = Fixture()
        val connection = fixture.connect(fixture.policy(send = PermissionMode.ALLOW))
        val first = fixture.submit(connection, "first-semantic")
        val second = fixture.engine.submit(
            fixture.grant(connection, Capability.SEND), "regenerated",
            OperationSpec(COMMAND, OTHER_FINGERPRINT, "Same send with regenerated headers"),
        )
        val firstPermit = fixture.engine.startOperation(first.id, FINGERPRINT)
        val secondPermit = fixture.engine.startOperation(second.id, OTHER_FINGERPRINT)
        var effects = 0
        fixture.engine.withCommitPermit(firstPermit, FINGERPRINT) { effects++ }
        expect(PolicyError.CONFLICT) {
            fixture.engine.withCommitPermit(secondPermit, OTHER_FINGERPRINT) { effects++ }
        }
        assertEquals(1, effects)
    }


    @Test
    fun `state payload reserves journal envelope bytes at the actual admission boundary`() {
        val caller = CallerIdentity(12345, "test.control", 1, listOf("c".repeat(64)))
        val connection = ConnectionRecord(
            id = "d".repeat(64), caller = caller, label = "Agent",
            policy = ConnectionPolicy.proposed(setOf("account-a")), revision = 0,
            tokenHash = "e".repeat(64), createdAt = 1,
        )
        val empty = PolicyState(connections = mapOf(connection.id to connection))
        val prototype = OperationRecord(
            id = "1".padStart(64, '0'), connectionId = connection.id, caller = caller,
            connectionRevision = 0, globalRevision = 0, clientOperationId = "1".padStart(128, '0'),
            capability = Capability.READ, requestedAccountIds = setOf("account-a"), canonicalCommand = null,
            commandHash = FINGERPRINT, fingerprint = OTHER_FINGERPRINT, summary = "",
            createdAt = 1, expiresAt = 2, state = OperationState.SUCCEEDED,
            commitAttempted = true, resultJson = "\"\"",
        )
        val baseBytes = PolicyStateCodec.estimatedEncodedBytes(empty)
        val rowBytes = PolicyStateCodec.estimatedEncodedBytes(
            empty.copy(operations = mapOf(prototype.id to prototype)),
        ) - baseBytes
        val fullPadding = "x".repeat(8_000)
        val fullResult = "\"" + fullPadding + "\""
        fun boundaryState(target: Long): PolicyState {
            val fullRowBytes = rowBytes + fullPadding.length + 1 // Comma between array rows.
            val remaining = target - baseBytes - rowBytes
            val count = (remaining / fullRowBytes).toInt()
            val tail = (remaining % fullRowBytes).toInt()
            check(count + 1 <= PolicyLimits().maxStoredOperations)
            check(tail + 2 <= PolicyLimits().maxResultBytes)
            val rows = (0..count).map { index ->
                prototype.copy(
                    id = (index + 1).toString(16).padStart(64, '0'),
                    clientOperationId = (index + 1).toString(16).padStart(128, '0'),
                    resultJson = if (index == count) "\"" + "x".repeat(tail) + "\"" else fullResult,
                )
            }
            return empty.copy(operations = rows.associateBy { it.id }).also {
                assertEquals(target, PolicyStateCodec.estimatedEncodedBytes(it))
            }
        }
        val accepted = boundaryState(PolicyStateCodec.MAX_PAYLOAD_BYTES - 1)
        assertTrue(PolicyStateCodec.estimatedEncodedBytes(accepted) + 1_024 <= PolicyStateCodec.MAX_JOURNAL_BYTES)
        PolicyStateCodec.fromMap(PolicyStateCodec.toMap(accepted))
        val lacksEnvelopeRoom = boundaryState(PolicyStateCodec.MAX_JOURNAL_BYTES - 512)
        expectException<IllegalStateException> {
            PolicyStateCodec.fromMap(PolicyStateCodec.toMap(lacksEnvelopeRoom))
        }
    }


    @Test
    fun `completed traffic cannot hide pending approval from local inbox`() {
        val fixture = Fixture()
        val connection = fixture.connect()
        val waiting = fixture.submit(connection, "waiting-for-user")
        repeat(100) { index ->
            fixture.now++
            val read = fixture.engine.submit(
                fixture.grant(connection, Capability.READ), "completed-read-" + index, fixture.spec(),
            )
            val permit = fixture.engine.startOperation(read.id, FINGERPRINT)
            fixture.engine.withCommitPermit(permit, FINGERPRINT) { Unit }
            fixture.engine.completeOperation(permit, "{}")
        }
        assertTrue(fixture.engine.operationsForLocalUi(100).none { it.state == OperationState.PENDING })
        assertEquals(listOf(waiting.id), fixture.engine.pendingOperationsForLocalUi().map { it.id })
        assertEquals(listOf(waiting.id), fixture.engine.pendingOperationsForLocalUi(1).map { it.id })
        fixture.engine.approveOperationLocally(waiting.id, FINGERPRINT)
        assertTrue(fixture.engine.pendingOperationsForLocalUi().isEmpty())
    }

    @Test
    fun `preparation mode belongs to exact connection and rechecks authority`() {
        val fixture = Fixture()
        val allowed = fixture.connect()
        val askPolicy = fixture.policy().let {
            it.copy(permissions = it.permissions + (Capability.READ to PermissionMode.ASK))
        }
        val asking = fixture.connect(askPolicy)
        val allowedGrant = fixture.grant(allowed, Capability.READ)
        val askingGrant = fixture.grant(asking, Capability.READ)
        assertEquals(PermissionMode.ALLOW, fixture.engine.preparationMode(allowedGrant))
        assertEquals(PermissionMode.ASK, fixture.engine.preparationMode(askingGrant))
        val record = fixture.engine.connectionsForLocalUi().single { it.id == asking.connectionId }
        fixture.engine.updateConnectionLocally(record.id, record.revision, record.label, fixture.policy())
        expect(PolicyError.DENIED) { fixture.engine.preparationMode(askingGrant) }
        assertEquals(PermissionMode.ALLOW, fixture.engine.preparationMode(allowedGrant))
    }

    @Test
    fun `completed traffic cannot hide unresolved unknown from local recovery inbox`() {
        val fixture = Fixture()
        val connection = fixture.connect(fixture.policy(send = PermissionMode.ALLOW))
        val unknown = fixture.submit(connection, "ambiguous-old")
        val permit = fixture.engine.startOperation(unknown.id, FINGERPRINT)
        fixture.engine.withCommitPermit(permit, FINGERPRINT) { Unit }
        fixture.engine.markUnknown(permit)
        repeat(100) { index ->
            fixture.now++
            val read = fixture.engine.submit(
                fixture.grant(connection, Capability.READ), "new-read-" + index, fixture.spec(),
            )
            val readPermit = fixture.engine.startOperation(read.id, FINGERPRINT)
            fixture.engine.withCommitPermit(readPermit, FINGERPRINT) { Unit }
            fixture.engine.completeOperation(readPermit, "{}")
        }
        assertTrue(fixture.engine.operationsForLocalUi(100).none { it.state == OperationState.UNKNOWN })
        assertEquals(listOf(unknown.id), fixture.engine.unresolvedUnknownOperationsForLocalUi(1).map { it.id })
        fixture.engine.allowNewAttemptLocally(unknown.id, FINGERPRINT)
        assertTrue(fixture.engine.unresolvedUnknownOperationsForLocalUi().isEmpty())
        assertEquals(OperationState.UNKNOWN, fixture.engine.operationForLocalUi(unknown.id).state)
        expect(PolicyError.CONFLICT) { fixture.engine.startOperation(unknown.id, FINGERPRINT) }
        expect(PolicyError.CONFLICT) { fixture.engine.allowNewAttemptLocally(unknown.id, FINGERPRINT) }
    }

    @Test
    fun `revoked connection cannot be forgotten until ambiguous operation acknowledged locally`() {
        val fixture = Fixture()
        val connection = fixture.connect(fixture.policy(send = PermissionMode.ALLOW))
        val unknown = fixture.submit(connection, "ambiguous-before-revoke")
        val permit = fixture.engine.startOperation(unknown.id, FINGERPRINT)
        fixture.engine.withCommitPermit(permit, FINGERPRINT) { Unit }
        fixture.engine.revokeConnectionLocally(connection.connectionId, 0)
        expect(PolicyError.OUTCOME_UNKNOWN) { fixture.engine.deleteConnectionLocally(connection.connectionId, 1) }
        fixture.engine.markUnknown(permit)
        fixture.currentCallers.clear()
        expect(PolicyError.OUTCOME_UNKNOWN) { fixture.engine.deleteConnectionLocally(connection.connectionId, 1) }
        expect(PolicyError.CONFLICT) { fixture.engine.allowNewAttemptLocally(unknown.id, OTHER_FINGERPRINT) }
        fixture.engine.allowNewAttemptLocally(unknown.id, FINGERPRINT)
        assertTrue(fixture.engine.unresolvedUnknownOperationsForLocalUi().isEmpty())
        expect(PolicyError.CONFLICT) { fixture.engine.deleteConnectionLocally(connection.connectionId, 0) }
        fixture.engine.deleteConnectionLocally(connection.connectionId, 1)
        assertTrue(fixture.engine.connectionsForLocalUi().isEmpty())
        fixture.currentCallers.add(fixture.caller)
        expect(PolicyError.DENIED) { fixture.grant(connection, Capability.READ) }
    }

    @Test
    fun `local recovery cancels queued and prestarted matching work across connections`() {
        listOf(false, true).forEach { prestart ->
            val fixture = Fixture()
            val first = fixture.connect(fixture.policy(send = PermissionMode.ALLOW))
            val second = fixture.connect(fixture.policy(send = PermissionMode.ALLOW))
            val operation = fixture.submit(first, "ambiguous")
            val oldRequest = fixture.submit(second, "old-queued")
            val oldPermit = if (prestart) fixture.engine.startOperation(oldRequest.id, FINGERPRINT) else null
            val permit = fixture.engine.startOperation(operation.id, FINGERPRINT)
            var effects = 0
            fixture.engine.withCommitPermit(permit, FINGERPRINT) { effects++ }
            fixture.engine.markUnknown(permit)
            fixture.engine.allowNewAttemptLocally(operation.id, FINGERPRINT)
            assertEquals(OperationState.CANCELLED, fixture.engine.operationForLocalUi(oldRequest.id).state)
            expect(PolicyError.CONFLICT) {
                if (oldPermit == null) fixture.engine.startOperation(oldRequest.id, FINGERPRINT)
                else fixture.engine.withCommitPermit(oldPermit, FINGERPRINT) { effects++ }
            }
            assertEquals(1, effects)
            val fresh = fixture.submit(second, "explicit-fresh-request")
            assertEquals(OperationState.READY, fresh.state)
            assertEquals(OperationState.UNKNOWN, fixture.engine.operationForLocalUi(operation.id).state)
        }
    }

    @Test
    fun `local recovery rejects matching old preparation even after original connection forgotten`() {
        val fixture = Fixture()
        val first = fixture.connect(fixture.policy(send = PermissionMode.ALLOW))
        val second = fixture.connect(fixture.policy(send = PermissionMode.ALLOW))
        val oldPreparation = fixture.grant(second, Capability.SEND)
        val unrelatedPreparation = fixture.grant(second, Capability.SEND)
        val operation = fixture.submit(first, "ambiguous-preparation")
        val permit = fixture.engine.startOperation(operation.id, FINGERPRINT)
        fixture.engine.withCommitPermit(permit, FINGERPRINT) { Unit }
        fixture.engine.markUnknown(permit)
        fixture.engine.allowNewAttemptLocally(operation.id, FINGERPRINT)
        fixture.engine.revokeConnectionLocally(first.connectionId, 0)
        fixture.engine.deleteConnectionLocally(first.connectionId, 1)
        expect(PolicyError.CONFLICT) { fixture.engine.submit(oldPreparation, "old-preparation", fixture.spec()) }
        val unrelated = fixture.engine.submit(
            unrelatedPreparation, "unrelated",
            OperationSpec("""{"draft":"different"}""", OTHER_FINGERPRINT, "Different draft"),
        )
        assertEquals(OperationState.READY, unrelated.state)
        assertEquals(OperationState.READY, fixture.submit(second, "fresh-after-recovery").state)
    }

    @Test
    fun `preparation cannot cross engine reconstruction and failed recovery preserves quarantine`() {
        val fixture = Fixture()
        val connection = fixture.connect(fixture.policy(send = PermissionMode.ALLOW))
        val oldGrant = fixture.grant(connection, Capability.SEND)
        fixture.engine = fixture.newEngine()
        expect(PolicyError.DENIED) { fixture.engine.submit(oldGrant, "old-instance", fixture.spec()) }
        val operation = fixture.submit(connection, "unknown")
        val permit = fixture.engine.startOperation(operation.id, FINGERPRINT)
        fixture.engine.withCommitPermit(permit, FINGERPRINT) { Unit }
        fixture.engine.markUnknown(permit)
        fixture.repository.failWhen = { it.operations[operation.id]?.retryAllowedByUser == true }
        expectException<IOException> { fixture.engine.allowNewAttemptLocally(operation.id, FINGERPRINT) }
        fixture.repository.failWhen = null
        assertFalse(fixture.engine.operationForLocalUi(operation.id).retryAllowedByUser)
        expect(PolicyError.OUTCOME_UNKNOWN) { fixture.submit(connection, "still-blocked") }
    }

    @Test
    fun `caller revocation retires queued and unclaimed work together and survives reload`() {
        val f = Fixture()
        val connected = f.connect(f.policy(send = PermissionMode.ALLOW))
        val sibling = f.connect(f.policy(send = PermissionMode.ALLOW))
        val pending = f.engine.requestConnection(f.caller, "Pending")
        val approved = f.engine.requestConnection(f.caller, "Approved")
        val row = f.engine.connectionRequestsForLocalUi().single { it.id == approved.requestId }
        f.engine.approveConnectionLocally(row.id, row.createdAt, "Approved", f.policy())
        val queued = f.submit(sibling, "queued")
        val running = f.submit(connected, "before-commit")
        val runningPermit = f.engine.startOperation(running.id, FINGERPRINT)
        val committed = f.submit(connected, "committed")
        val committedPermit = f.engine.startOperation(committed.id, FINGERPRINT)
        var effects = 0
        f.engine.withCommitPermit(committedPermit, FINGERPRINT) { effects++ }
        f.engine.completeOperation(committedPermit, """{"status":"queued"}""")
        val other = f.caller.copy(uid = 12346, packageName = "test.other")
        f.currentCallers.add(other)
        val unaffected = f.engine.requestConnection(other, "Independent")

        f.engine.revokeCallerLocally(f.caller)

        expect(PolicyError.CONFLICT) {
            f.engine.withCommitPermit(runningPermit, FINGERPRINT) { effects++ }
        }
        f.repository.reload()
        f.engine = f.newEngine()
        assertEquals(1, effects)
        assertEquals(OperationState.CANCELLED, f.engine.operationForLocalUi(queued.id).state)
        assertEquals(OperationState.CANCELLED, f.engine.operationForLocalUi(running.id).state)
        assertEquals(OperationState.SUCCEEDED, f.engine.operationForLocalUi(committed.id).state)
        for (connection in listOf(connected, sibling)) {
            expect(PolicyError.DENIED) { f.grant(connection, Capability.READ) }
        }
        for (ticket in listOf(pending, approved)) {
            assertEquals(ConnectionRequestState.DENIED,
                f.engine.connectionRequestStatus(f.caller, ticket.requestId, ticket.proof))
            expect(PolicyError.DENIED) { f.engine.claimConnection(f.caller, ticket.requestId, ticket.proof) }
        }
        assertEquals(ConnectionRequestState.PENDING,
            f.engine.connectionRequestStatus(other, unaffected.requestId, unaffected.proof))
    }

    @Test
    fun `fixed access migrates paired connections without dispatching legacy pending work`() {
        val f = Fixture()
        val active = f.connect()
        val revoked = f.connect()
        f.engine.revokeConnectionLocally(revoked.connectionId, 0)
        val old = f.submit(active, "old-request")
        val accounts = (1..65).map { "account-$it" }.toMutableSet().apply { add("account-a") }
        f.engine = f.newEngine { accounts }
        f.engine.refreshConnectedAccounts()
        f.repository.reload()
        assertEquals(OperationState.CANCELLED, f.engine.operationForLocalUi(old.id).state)
        // A retained session can read its accounts without the later full-install approval for shared bytes.
        assertFalse(f.engine.hasFullStorageAccess(f.grant(active, Capability.READ)))
        Capability.entries.forEach { capability ->
            val grant = f.engine.authorizePrepare(f.caller, active.token, capability, setOf("account-65"))
            assertEquals(PermissionMode.ALLOW, f.engine.preparationMode(grant))
        }
        expect(PolicyError.DENIED) { f.grant(revoked, Capability.READ) }
        expect(PolicyError.DENIED) { f.engine.authorizePrepare(f.caller, "f".repeat(64), Capability.SEND, setOf("account-a")) }
        val queued = f.submit(active, "new-request")
        accounts.add("account-c")
        f.engine.refreshConnectedAccounts()
        assertTrue("account-c" in f.grant(active, Capability.READ).allowedAccountIds)
        assertEquals(OperationState.READY, f.engine.operationForLocalUi(queued.id).state)
        val global = f.engine.globalPolicyForLocalUi()
        f.engine.setEnabledLocally(false, global.revision)
        assertTrue(f.engine.isEnabled())
    }

    @Test
    fun `global storage targets recheck full consent and account roster at commit`() {
        val fixture = Fixture()
        val paired = fixture.connect()
        val roster = mutableSetOf("account-a")
        var approved = false
        fixture.engine = McpPolicyEngine(
            fixture.repository, isPrincipalCurrent = { it == fixture.caller }, clock = { fixture.now },
            connectedAccountIds = { roster.toSet() }, hasFullBrokerApproval = { approved },
        )
        val engine = fixture.engine
        engine.refreshConnectedAccounts()
        fun grant() = engine.authorizePrepare(fixture.caller, paired.token, Capability.APPLICATION, emptySet())
        expect(PolicyError.DENIED) { engine.requireGlobalStorageTargetAccess(grant()) }
        approved = true
        fun queue(id: String): DispatchPermit {
            val allowed = grant()
            engine.requireGlobalStorageTargetAccess(allowed)
            val submitted = engine.submit(allowed, id, OperationSpec("{}", FINGERPRINT, "Adjust storage target"))
            return engine.startOperation(submitted.id, FINGERPRINT)
        }
        val permitted = queue("storage-1")
        assertEquals(7, engine.withGlobalStorageTargetPermit(permitted, FINGERPRINT) { 7 })
        engine.completeOperation(permitted, "{}")
        val staleConsent = queue("storage-2")
        approved = false
        expect(PolicyError.DENIED) {
            engine.withGlobalStorageTargetPermit(staleConsent, FINGERPRINT) { error("Revoked") }
        }
        approved = true
        val staleRoster = queue("storage-3")
        roster += "account-b"
        expect(PolicyError.DENIED) {
            engine.withGlobalStorageTargetPermit(staleRoster, FINGERPRINT) { error("Partial roster") }
        }
    }

    private class Fixture(val limits: PolicyLimits = PolicyLimits()) {
        val caller = CallerIdentity(12345, "test.control", 1, listOf("c".repeat(64)))
        val currentCallers = mutableSetOf(caller)
        val repository = MemoryRepository()
        var now = 1_000_000L
        private var nextSecret = 0L
        var engine = newEngine()

        init {
            engine.setEnabledLocally(true, 0)
        }

        fun newEngine(accountIds: (() -> Set<String>)? = null) = McpPolicyEngine(
            repository, isPrincipalCurrent = { it in currentCallers }, clock = { now },
            newSecret = { (++nextSecret).toString(16).padStart(64, '0') }, limits = limits, connectedAccountIds = accountIds,
        )

        fun policy(
            accounts: Set<String> = setOf("account-a"),
            send: PermissionMode = PermissionMode.ASK,
        ): ConnectionPolicy = ConnectionPolicy.proposed(accounts).let {
            it.copy(permissions = it.permissions + (Capability.SEND to send))
        }

        fun connect(connectionPolicy: ConnectionPolicy = policy()): ClaimedConnection {
            val ticket = engine.requestConnection(caller, "Agent")
            val row = engine.connectionRequestsForLocalUi().first { it.id == ticket.requestId }
            engine.approveConnectionLocally(ticket.requestId, row.createdAt, "Agent", connectionPolicy)
            return engine.claimConnection(caller, ticket.requestId, ticket.proof)
        }

        fun grant(connection: ClaimedConnection, capability: Capability): PreparationGrant =
            engine.authorizePrepare(caller, connection.token, capability, setOf("account-a"))

        fun spec() = OperationSpec(COMMAND, FINGERPRINT, "Send prepared draft")

        fun submit(connection: ClaimedConnection, key: String): OperationView =
            engine.submit(grant(connection, Capability.SEND), key, spec())
    }

    private class MemoryRepository(var state: PolicyState = PolicyState()) : PolicyRepository {
        var failWhen: ((PolicyState) -> Boolean)? = null

        fun reload() {
            state = PolicyStateCodec.fromMap(PolicyStateCodec.toMap(state))
        }

        @Synchronized
        override fun <T> transact(change: (PolicyState) -> PolicyUpdate<T>): T {
            val update = change(state)
            if (failWhen?.invoke(update.state) == true) throw IOException("synthetic persistence failure")
            state = update.state
            return update.value
        }
    }

    private fun expect(code: PolicyError, action: () -> Unit): McpPolicyException =
        expectException<McpPolicyException>(action).also { assertEquals(code, it.code) }

    private inline fun <reified T : Throwable> expectException(action: () -> Unit): T {
        try {
            action()
        } catch (failure: Throwable) {
            if (failure is T) return failure
            throw AssertionError("Unexpected exception type", failure)
        }
        throw AssertionError("Expected exception")
    }

    companion object {
        private const val COMMAND = """{"draft":"draft-1"}"""
        private val FINGERPRINT = "a".repeat(64)
        private val OTHER_FINGERPRINT = "b".repeat(64)
    }
}
