package app.smallthings.email.feature.mcp.storage

import android.content.Context
import android.content.ContextWrapper
import app.smallthings.email.feature.mcp.policy.CallerIdentity
import app.smallthings.email.feature.mcp.policy.Capability
import app.smallthings.email.feature.mcp.policy.ClaimedConnection
import app.smallthings.email.feature.mcp.policy.ConnectionPolicy
import app.smallthings.email.feature.mcp.policy.ConnectionRecord
import app.smallthings.email.feature.mcp.policy.McpPolicyEngine
import app.smallthings.email.feature.mcp.policy.McpPolicyException
import app.smallthings.email.feature.mcp.policy.PolicyError
import app.smallthings.email.feature.mcp.policy.PolicyState
import app.smallthings.email.feature.mcp.policy.PolicyStateCodec
import app.smallthings.email.feature.mcp.policy.PolicyUpdate
import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
@Config(shadows = [HostDirectoryOsShadow::class])
class AtomicPolicyRepositoryTest {
    private lateinit var directory: File
    private lateinit var context: Context
    private val journal get() = File(directory, "email-mcp/policy.json")

    @Before fun setUp() {
        directory = Files.createTempDirectory("email-mcp-policy-test").toFile()
        context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun getApplicationContext(): Context = this
            override fun getNoBackupFilesDir(): File = directory
        }
    }
    @After fun tearDown() { directory.deleteRecursively() }

    private fun state(repository: AtomicPolicyRepository): PolicyState =
        repository.transact { PolicyUpdate(it, it) }

    @Test fun constructorDoesNotReadStorageAndFirstReadDefaultsDisabled() {
        val repository = AtomicPolicyRepository(context)
        assertFalse(journal.parentFile!!.exists())
        assertFalse(state(repository).enabled)
        assertFalse(journal.exists())
    }

    @Test fun committedStateSurvivesRepositoryRestart() {
        val repository = AtomicPolicyRepository(context)
        repository.transact { PolicyUpdate(it.copy(enabled = true, revision = 1), Unit) }
        val restored = state(AtomicPolicyRepository(context))
        assertTrue(restored.enabled)
        assertEquals(1L, restored.revision)
    }

    @Test fun identicalAndEqualReadTransactionsNeverRewriteJournal() {
        val repository = AtomicPolicyRepository(context)
        repository.transact { PolicyUpdate(it.copy(enabled = true, revision = 1), Unit) }
        val bytes = journal.readBytes()
        val sentinel = 1_234_000L
        assertTrue(journal.setLastModified(sentinel))
        repeat(20) {
            state(repository)
            repository.transact { before -> PolicyUpdate(before.copy(), Unit) }
        }
        assertEquals(sentinel, journal.lastModified())
        assertArrayEquals(bytes, journal.readBytes())
    }

    @Test fun corruptionLatchesUnavailableWithoutResetOrCallbackExecution() {
        val repository = AtomicPolicyRepository(context)
        repository.transact { PolicyUpdate(it.copy(enabled = true, revision = 1), Unit) }
        val committed = journal.readBytes()
        journal.writeText("corrupt")
        val failed = AtomicPolicyRepository(context)
        assertThrows(McpStorageException::class.java) { state(failed) }
        assertEquals("corrupt", journal.readText())
        journal.writeBytes(committed)
        var called = false
        assertThrows(McpStorageException::class.java) {
            failed.transact { called = true; PolicyUpdate(it, Unit) }
        }
        assertFalse(called)
        assertTrue(state(AtomicPolicyRepository(context)).enabled)
    }

    @Test fun malformedSigningKeyFailsClosedWithoutDisclosingPrivateJournalData() {
        val marker = "synthetic-private-journal-marker"
        val row = ConnectionRecord(
            id = "a".repeat(64),
            caller = CallerIdentity(12345, "test.broker", 1L, listOf("b".repeat(64))),
            label = "Synthetic",
            policy = ConnectionPolicy.proposed(setOf("account")),
            revision = 0,
            tokenHash = "c".repeat(64),
            createdAt = 1,
            sessionSigningKey = marker,
        )
        val invalidState = PolicyState(connections = mapOf(row.id to row))
        DurableJsonFile(journal, 256 * 1024, 10_000).write(PolicyStateCodec.toMap(invalidState))
        val original = journal.readBytes()
        val repository = AtomicPolicyRepository(context)

        repeat(2) {
            val failure = assertThrows(McpStorageException::class.java) {
                repository.transact { error("Invalid authority was admitted") }
            }
            assertEquals("Agent access storage unavailable", failure.message)
            assertNull(failure.cause)
            assertFalse(failure.stackTraceToString().contains(marker))
        }
        assertTrue(original.contentEquals(journal.readBytes()))
    }

    @Test fun oneApprovalReconnectsThroughRealJournalsUntilDurableRevocation() {
        val caller = CallerIdentity(12345, "test.synthetic.broker", 1L, listOf("b".repeat(64)))
        val clock = { 1_234_000L }

        fun freshAuthority(): Pair<BrokerAccessStore, McpPolicyEngine> {
            val brokers = BrokerAccessStore(context, clock)
            val engine = McpPolicyEngine(
                AtomicPolicyRepository(context),
                isPrincipalCurrent = { it == caller && brokers.allowed(it) },
                clock = clock,
                connectedAccountIds = { setOf("account") },
                hasCachedBrokerGrant = brokers::hasCachedGrant,
                hasFullBrokerApproval = brokers::hasFullAccess,
            )
            engine.refreshConnectedAccounts()
            return brokers to engine
        }

        fun claim(engine: McpPolicyEngine): ClaimedConnection {
            val ticket = engine.requestConnection(caller, "Synthetic runner")
            assertTrue(ticket.approved)
            return engine.claimConnection(caller, ticket.requestId, ticket.proof)
        }

        fun read(engine: McpPolicyEngine, session: ClaimedConnection) {
            val grant = engine.authorizePrepare(caller, session.token, Capability.READ, setOf("account"))
            assertEquals("synthetic", engine.withReadPermit(grant) { "synthetic" })
        }

        val first = run {
            val (brokers, engine) = freshAuthority()
            val consent = brokers.request(caller, "Synthetic installed broker")
            brokers.approve(consent.nonce)
            claim(engine)
        }

        val second = run {
            val (brokers, engine) = freshAuthority()
            assertTrue(brokers.hasFullAccess(caller))
            assertTrue(brokers.pendingForLocalUi().isEmpty())
            read(engine, first)
            val next = claim(engine)
            assertEquals(first.connectionId, next.connectionId)
            assertTrue(first.token != next.token)
            read(engine, next)
            read(engine, first)
            val persistedGrant = brokers.grantsForLocalUi().single()
            engine.withBrokerRevocation {
                brokers.revoke(persistedGrant.id, persistedGrant.revision)
                engine.revokeCallerLocally(caller)
            }
            next
        }

        val (brokers, restarted) = freshAuthority()
        assertFalse(brokers.allowed(caller))
        assertFalse(restarted.hasSessionApproval(caller))
        assertTrue(restarted.connectionsForLocalUi().single().revoked)
        for (session in listOf(first, second)) {
            val denied = assertThrows(McpPolicyException::class.java) { read(restarted, session) }
            assertEquals(PolicyError.DENIED, denied.code)
        }
        val denied = assertThrows(McpPolicyException::class.java) {
            restarted.requestConnection(caller, "Revoked runner")
        }
        assertEquals(PolicyError.DENIED, denied.code)
        assertTrue(brokers.pendingForLocalUi().isEmpty())
    }

    @Test fun failedCommitDoesNotReturnSuccessAndFutureCallsFailClosed() {
        val repository = AtomicPolicyRepository(context)
        assertFalse(state(repository).enabled)
        assertTrue(journal.parentFile!!.delete())
        journal.parentFile!!.writeText("blocked")
        var acknowledged = false
        assertThrows(McpStorageException::class.java) {
            repository.transact { PolicyUpdate(it.copy(enabled = true, revision = 1), Unit) }
            acknowledged = true
        }
        assertFalse(acknowledged)
        journal.parentFile!!.delete()
        var called = false
        assertThrows(McpStorageException::class.java) {
            repository.transact { called = true; PolicyUpdate(it, Unit) }
        }
        assertFalse(called)
    }
}
