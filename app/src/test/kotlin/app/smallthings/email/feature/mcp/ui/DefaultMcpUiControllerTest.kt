package app.smallthings.email.feature.mcp.ui

import android.content.Context
import android.content.ContextWrapper
import app.smallthings.email.feature.mcp.android.AndroidCallerIdentity
import app.smallthings.email.feature.mcp.backend.MailAccount
import app.smallthings.email.feature.mcp.backend.MailAddress
import app.smallthings.email.feature.mcp.backend.MailIdentity
import app.smallthings.email.feature.mcp.policy.*
import app.smallthings.email.feature.mcp.storage.BrokerAccessStore
import app.smallthings.email.feature.mcp.storage.HostDirectoryOsShadow
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Synthetic policy + isolated temporary authority storage; never opens an app mail store. */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [HostDirectoryOsShadow::class])
class DefaultMcpUiControllerTest {
    private lateinit var fixture: Fixture

    @Before fun setup() {
        HostDirectoryOsShadow.reset()
        fixture = Fixture()
    }
    @After fun cleanup() {
        try {
            fixture.directory.deleteRecursively()
        } finally {
            HostDirectoryOsShadow.reset()
        }
    }

    @Test
    fun connectedAppChildUsesTheCompleteCallerIdentityWhenAPackageIsReinstalled() = runBlocking {
        fixture.enable()
        val connection = fixture.connect()
        fixture.controller.refresh()
        val first = fixture.controller.snapshots.value
        assertEquals(first.brokers.single().id, first.connections.single { it.id == connection.connectionId }.brokerGrantId)

        val replacement = fixture.caller.copy(firstInstallTime = 2, signerDigests = listOf("b".repeat(64)))
        val oldGrant = fixture.brokers.grantsForLocalUi().single()
        fixture.brokers.revoke(oldGrant.id, oldGrant.revision)
        fixture.current.remove(fixture.caller)
        fixture.current.add(replacement)
        fixture.brokers.approve(fixture.brokers.request(replacement, "Control").nonce)
        fixture.controller.refresh()
        val next = fixture.controller.snapshots.value
        assertEquals(first.brokers.single().broker.packageName, next.brokers.single().broker.packageName)
        val history = next.connections.single { it.id == connection.connectionId }
        assertNull(history.brokerGrantId)
        assertFalse(history.enabled)
    }

    @Test
    fun `first broker setup enables access but later broker approval preserves user disable`() = runBlocking {
        val initial = fixture.brokers.request(fixture.caller, "Control")
        assertEquals(McpUiOutcome.APPLIED, fixture.controller.approveBroker(initial.nonce))
        assertTrue(fixture.policy.isEnabled())
        val revision = fixture.policy.globalPolicyForLocalUi().revision
        assertEquals(McpUiOutcome.APPLIED, fixture.controller.setEnabled(false, revision))
        val other = fixture.caller.copy(uid = 12346, packageName = "test.other")
        fixture.current.add(other)
        val next = fixture.brokers.request(other, "Other")
        assertEquals(McpUiOutcome.APPLIED, fixture.controller.approveBroker(next.nonce))
        assertTrue(fixture.brokers.allowed(other))
        assertFalse(fixture.policy.isEnabled())
    }

    @Test
    fun `body page cannot publish after newer action invalidates generation while engine is suspended`() = runBlocking {
        val operation = fixture.pending()
        val review = requireNotNull(fixture.controller.operationReview(operation.id, operation.createdAt))
        val cursor = requireNotNull(review.body?.nextCursor)
        val gate = CompletableDeferred<McpPolicyEngine>()
        fixture.nextEngineGate = gate
        val page = async(start = CoroutineStart.UNDISPATCHED) {
            fixture.controller.operationBodyPage(operation.id, operation.createdAt, operation.fingerprint, cursor)
        }
        assertFalse(page.isCompleted)
        val disable = async(start = CoroutineStart.UNDISPATCHED) {
            fixture.controller.setEnabled(false, fixture.policy.globalPolicyForLocalUi().revision)
        }
        gate.complete(fixture.policy)
        assertNull(page.await())
        assertEquals(McpUiOutcome.APPLIED, disable.await())
    }

    @Test
    fun `refresh publishes global state read after account loading suspension`() = runBlocking {
        fixture.enable()
        val gate = CompletableDeferred<List<MailAccount>>()
        fixture.nextAccountsGate = gate
        val refresh = async(start = CoroutineStart.UNDISPATCHED) { fixture.controller.refresh() }
        assertFalse(refresh.isCompleted)
        fixture.policy.setEnabledLocally(false, fixture.policy.globalPolicyForLocalUi().revision)
        gate.complete(fixture.accounts)
        refresh.await()
        assertFalse(fixture.controller.snapshots.value.enabled)
        assertEquals(fixture.policy.globalPolicyForLocalUi().revision, fixture.controller.snapshots.value.revision)
    }

    @Test
    fun `approval rebuild rejects a changed draft and never schedules it`() = runBlocking {
        fixture.accounts = listOf(
            MailAccount("account", "Work", "first@example.invalid", emptyList()),
            MailAccount("other", "Work", "second@example.invalid", emptyList()),
        )
        val operation = fixture.pending()
        val review = requireNotNull(fixture.controller.operationReview(operation.id, operation.createdAt))
        assertEquals("Work (first@example.invalid)", review.request.accountName)
        fixture.previewFingerprint = "b".repeat(64)
        assertEquals(
            McpUiOutcome.STALE,
            fixture.controller.approveOperation(operation.id, operation.createdAt, operation.fingerprint),
        )
        assertEquals(OperationState.PENDING, fixture.policy.operationForLocalUi(operation.id).state)
        assertTrue(fixture.queued.isEmpty())
    }

    @Test
    fun `preview does not publish after caller installation stops matching`() = runBlocking {
        val operation = fixture.pending()
        fixture.afterPreview = { fixture.current.clear() }
        assertNull(fixture.controller.operationReview(operation.id, operation.createdAt))
        assertTrue(fixture.queued.isEmpty())
    }

    @Test
    fun `broker regrant invalidates old token and approved unclaimed connection`() = runBlocking {
        fixture.enable()
        val connection = fixture.connect()
        val request = fixture.policy.requestConnection(fixture.caller, "Waiting")
        val row = fixture.policy.connectionRequestsForLocalUi().single { it.id == request.requestId }
        fixture.policy.approveConnectionLocally(
            row.id, row.createdAt, "Waiting", ConnectionPolicy.proposed(setOf("account")),
        )
        // Simulate restart after durable broker denial but before connection cleanup.
        val grant = fixture.brokers.grantsForLocalUi().single()
        fixture.brokers.revoke(grant.id, grant.revision)
        val regrant = fixture.brokers.request(fixture.caller, "Control")
        assertEquals(McpUiOutcome.APPLIED, fixture.controller.approveBroker(regrant.nonce))
        assertTrue(fixture.brokers.allowed(fixture.caller))
        expectPolicyFailure {
            fixture.policy.authorizePrepare(fixture.caller, connection.token, Capability.READ, setOf("account"))
        }
        expectPolicyFailure {
            fixture.policy.claimConnection(fixture.caller, request.requestId, request.proof)
        }
    }

    @Test
    fun `body page rechecks TTL after engine suspension`() = runBlocking {
        val operation = fixture.pending()
        val review = requireNotNull(fixture.controller.operationReview(operation.id, operation.createdAt))
        val gate = CompletableDeferred<McpPolicyEngine>()
        fixture.nextEngineGate = gate
        val page = async(start = CoroutineStart.UNDISPATCHED) {
            fixture.controller.operationBodyPage(
                operation.id, operation.createdAt, operation.fingerprint, requireNotNull(review.body?.nextCursor),
            )
        }
        fixture.elapsed += McpBodyPreview.TTL_MILLIS
        gate.complete(fixture.policy)
        assertNull(page.await())
    }

    @Test
    fun `pending broker list exposes only live current ungranted callers`() = runBlocking {
        val ticket = fixture.brokers.request(fixture.caller, "Control")
        fixture.controller.refresh()
        assertEquals(listOf(ticket.nonce), fixture.controller.snapshots.value.pendingBrokers.map { it.nonce })
        fixture.current.clear()
        fixture.controller.refresh()
        assertTrue(fixture.controller.snapshots.value.pendingBrokers.isEmpty())
    }

    @Test
    fun `new broker approval cleans revoked records only after retiring their old tokens`() = runBlocking {
        fixture.enable()
        val oldConnection = fixture.connect()
        val oldGrant = fixture.brokers.grantsForLocalUi().single()
        fixture.brokers.revoke(oldGrant.id, oldGrant.revision)
        val other = fixture.caller.copy(uid = 12346, packageName = "test.other")
        fixture.current.add(other)
        val request = fixture.brokers.request(other, "Other")
        assertEquals(McpUiOutcome.APPLIED, fixture.controller.approveBroker(request.nonce))
        assertEquals(listOf(other), fixture.brokers.grantsForLocalUi().map { it.caller })
        assertTrue(fixture.policy.connectionsForLocalUi().single { it.id == oldConnection.connectionId }.revoked)
        expectPolicyFailure {
            fixture.policy.authorizePrepare(fixture.caller, oldConnection.token, Capability.READ, setOf("account"))
        }
    }

    @Test
    fun `unknown acknowledgement works after revocation without restoring or scheduling mail`() = runBlocking {
        val operation = fixture.unknown()
        val connection = fixture.policy.connectionsForLocalUi().single()
        fixture.policy.revokeConnectionLocally(connection.id, connection.revision)
        val broker = fixture.brokers.grantsForLocalUi().single()
        fixture.brokers.revoke(broker.id, broker.revision)
        fixture.current.clear()
        fixture.policy.setEnabledLocally(false, fixture.policy.globalPolicyForLocalUi().revision)
        fixture.controller.refresh()
        val recovery = fixture.controller.snapshots.value.recoveryRequests.single()
        assertEquals(operation.id, recovery.id)
        assertEquals(operation.clientOperationId, recovery.clientOperationId)
        assertEquals(McpUiCapability.SEND, recovery.capability)
        assertEquals(
            McpUiOutcome.APPLIED,
            fixture.controller.allowNewAttempt(recovery.id, recovery.revision, recovery.fingerprint),
        )
        val retained = fixture.policy.operationForLocalUi(operation.id)
        assertEquals(OperationState.UNKNOWN, retained.state)
        assertTrue(retained.retryAllowedByUser)
        assertNull(retained.canonicalCommand)
        assertFalse(fixture.policy.isEnabled())
        assertFalse(fixture.brokers.allowed(fixture.caller))
        assertTrue(fixture.policy.connectionsForLocalUi().single().revoked)
        assertTrue(fixture.controller.snapshots.value.recoveryRequests.isEmpty())
        assertTrue(fixture.queued.isEmpty())
        assertEquals(0, fixture.previewCalls)
        assertEquals(0, fixture.kindCalls)
    }

    @Test
    fun `unknown acknowledgement rejects wrong revision fingerprint and replayed acknowledgement`() = runBlocking {
        val operation = fixture.unknown()
        assertEquals(
            McpUiOutcome.STALE,
            fixture.controller.allowNewAttempt(operation.id, operation.createdAt + 1, operation.fingerprint),
        )
        assertEquals(
            McpUiOutcome.STALE,
            fixture.controller.allowNewAttempt(operation.id, operation.createdAt, "b".repeat(64)),
        )
        assertFalse(fixture.policy.operationForLocalUi(operation.id).retryAllowedByUser)
        assertEquals(
            McpUiOutcome.APPLIED,
            fixture.controller.allowNewAttempt(operation.id, operation.createdAt, operation.fingerprint),
        )
        assertEquals(
            McpUiOutcome.STALE,
            fixture.controller.allowNewAttempt(operation.id, operation.createdAt, operation.fingerprint),
        )
        assertTrue(fixture.queued.isEmpty())
        assertEquals(0, fixture.previewCalls)
    }

    @Test
    fun `forget requires prior revocation and refuses unresolved outcomes`() = runBlocking {
        val operation = fixture.unknown()
        val active = fixture.policy.connectionsForLocalUi().single()
        assertEquals(McpUiOutcome.DENIED, fixture.controller.forgetConnection(active.id, active.revision))
        fixture.policy.revokeConnectionLocally(active.id, active.revision)
        val revoked = fixture.policy.connectionsForLocalUi().single()
        fixture.controller.refresh()
        val row = fixture.controller.snapshots.value.connections.single()
        assertTrue(row.revoked)
        assertFalse(row.enabled)
        assertEquals(McpUiOutcome.STALE, fixture.controller.forgetConnection(active.id, active.revision))
        assertEquals(McpUiOutcome.UNAVAILABLE, fixture.controller.forgetConnection(revoked.id, revoked.revision))
        assertEquals(OperationState.UNKNOWN, fixture.policy.operationForLocalUi(operation.id).state)
        assertEquals(
            McpUiOutcome.APPLIED,
            fixture.controller.allowNewAttempt(operation.id, operation.createdAt, operation.fingerprint),
        )
        assertEquals(McpUiOutcome.APPLIED, fixture.controller.forgetConnection(revoked.id, revoked.revision))
        assertTrue(fixture.policy.connectionsForLocalUi().isEmpty())
        assertTrue(fixture.queued.isEmpty())
        assertEquals(0, fixture.previewCalls)
    }

    private fun expectPolicyFailure(action: () -> Unit) {
        try {
            action()
            fail("Expected denial")
        } catch (_: McpPolicyException) {
            // Exact failure class, not arbitrary storage or programming failure.
        }
    }

    private class Fixture : McpLocalServices {
        val directory: File = Files.createTempDirectory("email-mcp-local-ui-test").toFile()
        private val isolatedContext = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun getApplicationContext(): Context = this
            override fun getNoBackupFilesDir(): File = directory
        }
        var time = 1_000_000L
        var elapsed = 100L
        val caller = CallerIdentity(12345, "test.control", 1, listOf("c".repeat(64)))
        val current = mutableSetOf(caller)
        override val brokers = BrokerAccessStore(isolatedContext) { time }
        private val repository = MemoryRepository()
        val policy = McpPolicyEngine(repository, { it in current && brokers.allowed(it) }, { time })
        var accounts = listOf(MailAccount("account", "Account", "test@example.invalid", listOf(MailIdentity(index = 0, address = MailAddress("test@example.invalid")))))
        val queued = mutableListOf<String>()
        var nextEngineGate: CompletableDeferred<McpPolicyEngine>? = null
        var nextAccountsGate: CompletableDeferred<List<MailAccount>>? = null
        var previewFingerprint = "a".repeat(64)
        var afterPreview: (() -> Unit)? = null
        var previewCalls = 0
        var kindCalls = 0
        val controller = DefaultMcpUiController(this, Dispatchers.Unconfined, { time }, { elapsed })

        override suspend fun engine(): McpPolicyEngine {
            val gate = nextEngineGate
            nextEngineGate = null
            return gate?.await() ?: policy
        }

        override suspend fun localAccounts(): List<MailAccount> {
            val gate = nextAccountsGate
            nextAccountsGate = null
            return gate?.await() ?: accounts
        }

        override fun resolveCaller(caller: CallerIdentity): AndroidCallerIdentity? =
            if (caller in current) {
                AndroidCallerIdentity(caller.uid, caller.packageName, caller.firstInstallTime, caller.signerDigests, "Control")
            } else null

        override fun operationKind(record: OperationRecord): McpUiOperationKind {
            kindCalls++
            return McpUiOperationKind.SEND
        }

        override suspend fun loadPreview(record: OperationRecord): McpLocalPreview {
            previewCalls++
            val preview = McpLocalPreview(
                previewFingerprint, McpUiOperationKind.SEND, from = listOf("test@example.invalid"),
                to = listOf("recipient@example.invalid"), subject = "Synthetic", body = "x".repeat(10_000),
            )
            afterPreview?.invoke()
            return preview
        }

        override suspend fun enqueue(operationId: String) { queued.add(operationId) }

        fun enable() {
            if (!brokers.allowed(caller)) brokers.approve(brokers.request(caller, "Control").nonce)
            val global = policy.globalPolicyForLocalUi()
            if (!global.enabled) policy.setEnabledLocally(true, global.revision)
        }

        fun connect(): ClaimedConnection {
            val ticket = policy.requestConnection(caller, "Agent")
            val row = policy.connectionRequestsForLocalUi().single { it.id == ticket.requestId }
            policy.approveConnectionLocally(row.id, row.createdAt, "Agent", ConnectionPolicy.proposed(setOf("account")))
            return policy.claimConnection(caller, ticket.requestId, ticket.proof)
        }

        fun unknown(): OperationRecord {
            val operation = pending()
            policy.approveOperationLocally(operation.id, operation.fingerprint)
            val permit = policy.startOperation(operation.id, operation.fingerprint)
            policy.markUnknown(permit)
            return policy.operationForLocalUi(operation.id)
        }

        fun pending(): OperationRecord {
            enable()
            val connection = connect()
            val grant = policy.authorizePrepare(caller, connection.token, Capability.SEND, setOf("account"))
            val operation = policy.submit(grant, "synthetic-send", OperationSpec("{}", previewFingerprint, "Send draft"))
            return policy.operationForLocalUi(operation.id)
        }
    }

    private class MemoryRepository : PolicyRepository {
        private var state = PolicyState()
        @Synchronized override fun <T> transact(change: (PolicyState) -> PolicyUpdate<T>): T {
            val update = change(state)
            state = update.state
            return update.value
        }
    }
}
