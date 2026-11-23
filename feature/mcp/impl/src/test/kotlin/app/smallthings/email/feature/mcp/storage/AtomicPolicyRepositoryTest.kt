package app.smallthings.email.feature.mcp.storage

import android.content.Context
import android.content.ContextWrapper
import app.smallthings.email.feature.mcp.policy.PolicyState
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
