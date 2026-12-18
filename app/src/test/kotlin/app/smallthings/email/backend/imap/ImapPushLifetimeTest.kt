package app.smallthings.email.legacy.backend.imap

import app.smallthings.email.legacy.backend.api.BackendPusherCallback
import app.smallthings.email.legacy.logging.Log
import app.smallthings.email.legacy.mail.power.PowerManager
import app.smallthings.email.legacy.mail.power.WakeLock
import app.smallthings.email.legacy.mail.store.imap.IdleRefreshManager
import app.smallthings.email.legacy.mail.store.imap.IdleRefreshTimer
import app.smallthings.email.legacy.mail.store.imap.IdleRefreshTimeoutProvider
import app.smallthings.email.legacy.mail.store.imap.ImapStore
import java.io.IOException
import app.smallthings.email.legacy.controller.awaitQueuedMailboxSync
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import net.thunderbird.components.core.logging.testing.TestLogger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever

class ImapPushLifetimeTest {
    @Before
    fun initializeLoggerIfNeeded() {
        try {
            Log.logger
        } catch (_: UninitializedPropertyAccessException) {
            Log.logger = TestLogger()
        }
    }

    @Test
    fun initialSyncFailureReleasesWakeLockAndReportsTheSameError() {
        val events = mutableListOf<String>()
        val failure = IllegalStateException("Synthetic removed folder")
        val wakeLock = mock<WakeLock>()
        val power = mock<PowerManager> {
            on { newWakeLock("ImapFolderPusher") } doReturn wakeLock
        }
        val callback = object : ImapPusherCallback {
            override fun onPushEvent(folderServerId: String, lifetime: Job) {
                events += folderServerId
                throw failure
            }
            override fun onPushError(folderServerId: String, exception: Exception) {
                assertSame(failure, exception)
                events += "reported"
            }
            override fun onPushNotSupported() = error("Initial sync never entered IDLE")
        }

        folderPusher(power, callback).runPushLoop()

        assertEquals(listOf("synthetic-folder", "reported"), events)
        verify(wakeLock).acquire()
        verify(wakeLock).release()
    }

    @Test
    fun fatalInitialSyncErrorStillReleasesWakeLockAndPropagates() {
        val fatal = AssertionError("Synthetic fatal error")
        val wakeLock = mock<WakeLock>()
        val power = mock<PowerManager> {
            on { newWakeLock("ImapFolderPusher") } doReturn wakeLock
        }
        val callback = object : ImapPusherCallback {
            override fun onPushEvent(folderServerId: String, lifetime: Job) { throw fatal }
            override fun onPushError(folderServerId: String, exception: Exception) =
                error("Fatal error should propagate")
            override fun onPushNotSupported() = error("Initial sync never entered IDLE")
        }

        assertSame(fatal, assertThrows(AssertionError::class.java) { folderPusher(power, callback).runPushLoop() })
        verify(wakeLock).release()
    }

    @Test
    fun stoppedFolderDoesNotAcquireWakeLockOrSynchronize() {
        val power = mock<PowerManager>()
        val callback = mock<ImapPusherCallback>()
        val pusher = folderPusher(power, callback)
        pusher.stop()
        pusher.runPushLoop()

        verifyNoInteractions(power, callback)
    }

    @Test
    fun reconnectRetiresQueuedSyncAndReleasesEachOldWakeLock() {
        val queue = LinkedBlockingQueue<Runnable>()
        val executor = Executors.newSingleThreadExecutor()
        try {
            repeat(2) {
                val wake = mock<WakeLock>()
                val queued = CountDownLatch(1)
                val returnFromEnqueue = CountDownLatch(1)
                val callback = mock<ImapPusherCallback>()
                whenever(callback.onPushEvent(any(), any())).thenAnswer { call ->
                    awaitQueuedMailboxSync(call.getArgument<Job>(1), enqueue = { command ->
                        queue.add(command)
                        queued.countDown()
                        check(returnFromEnqueue.await(5, TimeUnit.SECONDS))
                        command
                    }, remove = queue::remove) { error("Retired sync ran") }
                }
                val pusher = folderPusher(mock { on { newWakeLock(any()) } doReturn wake }, callback)
                val waiter = executor.submit { pusher.runPushLoop() }
                try {
                    assertTrue(queued.await(5, TimeUnit.SECONDS))
                    pusher.stop()
                } finally {
                    returnFromEnqueue.countDown()
                }
                waiter.get(5, TimeUnit.SECONDS)
                assertTrue(queue.isEmpty())
                verify(wake).acquire()
                verify(wake).release()
            }
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun stopAfterControllerClaimKeepsWakeLockUntilSyncCompletes() {
        val queue = LinkedBlockingQueue<Runnable>()
        val executor = Executors.newFixedThreadPool(2)
        val started = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val wake = mock<WakeLock>()
        val callback = mock<ImapPusherCallback>()
        whenever(callback.onPushEvent(any(), any())).thenAnswer { call ->
            awaitQueuedMailboxSync(call.getArgument<Job>(1), enqueue = { command ->
                queue.add(command)
                command
            }, remove = queue::remove) {
                started.countDown()
                check(finish.await(5, TimeUnit.SECONDS))
            }
        }
        val pusher = folderPusher(mock { on { newWakeLock(any()) } doReturn wake }, callback)
        try {
            val waiter = executor.submit { pusher.runPushLoop() }
            val controller = executor.submit { checkNotNull(queue.poll(5, TimeUnit.SECONDS)).run() }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            pusher.stop()
            verify(wake, never()).release()
            finish.countDown()
            controller.get(5, TimeUnit.SECONDS)
            waiter.get(5, TimeUnit.SECONDS)
            verify(wake).release()
        } finally {
            finish.countDown()
            pusher.stop()
            executor.shutdownNow()
        }
    }

    @Test
    fun folderUpdateAdmittedAfterBackendStopCannotCreateWorkers() {
        Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { dispatcher ->
            val backend = newBackend(dispatcher)
            val snapshotStarted = CountDownLatch(1)
            val deliverSnapshot = CountDownLatch(1)
            val caller = Executors.newSingleThreadExecutor()
            try {
                val update = caller.submit {
                    backend.pusher.updateFolders(object : AbstractCollection<String>() {
                        override val size = 1
                        override fun iterator(): Iterator<String> {
                            snapshotStarted.countDown()
                            check(deliverSnapshot.await(5, TimeUnit.SECONDS))
                            return listOf("synthetic-folder").iterator()
                        }
                    })
                }
                assertTrue(snapshotStarted.await(5, TimeUnit.SECONDS))
                backend.pusher.stop()
                deliverSnapshot.countDown()
                update.get(5, TimeUnit.SECONDS)
                assertTrue(backend.workers.isEmpty())
            } finally {
                deliverSnapshot.countDown()
                caller.shutdownNow()
                backend.pusher.stop()
            }
        }
    }

    @Test
    fun staleCallbacksCannotRetireReplacementForTheSameFolder() {
        Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { dispatcher ->
            val backend = newBackend(dispatcher)
            try {
                backend.pusher.updateFolders(listOf("synthetic-folder"))
                val first = backend.workers.single()
                backend.pusher.reconnect()
                val replacement = backend.workers.last()

                first.callback.onPushError("synthetic-folder", IllegalStateException("Synthetic stale worker"))
                first.callback.onPushEvent("synthetic-folder", Job())
                first.callback.onPushNotSupported()
                runBlocking { withContext(dispatcher) {} }

                assertEquals(2, backend.workers.size)
                verify(first.pusher).stop()
                verify(replacement.pusher).start()
                verifyNoInteractions(backend.callback, backend.idleRefresh)
                val lifetime = Job()
                replacement.callback.onPushEvent("synthetic-folder", lifetime)
                verify(backend.callback).onPushEvent("synthetic-folder", lifetime)
                verify(backend.idleRefresh).resetTimers()
            } finally {
                backend.pusher.stop()
            }
        }
    }

    @Test
    fun currentWorkerFailureSleepsThenRestartsTheSelectedFolder() {
        Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { dispatcher ->
            val backend = newBackend(dispatcher)
            val timer = mock<IdleRefreshTimer>()
            whenever(timer.isWaiting).thenReturn(true)
            lateinit var retry: () -> Unit
            val timeoutMs = 5 * 60 * 1_000L
            whenever(backend.idleRefresh.startTimer(eq(timeoutMs), any())).thenAnswer {
                retry = it.getArgument(1)
                timer
            }
            val failure = IOException("Synthetic current worker error")
            try {
                backend.pusher.updateFolders(listOf("synthetic-folder"))
                backend.workers.single().callback.onPushError("synthetic-folder", failure)
                verify(backend.callback).onPushError(failure)

                backend.pusher.updateFolders(listOf("synthetic-folder"))
                assertEquals(1, backend.workers.size)

                whenever(timer.isWaiting).thenReturn(false)
                retry()
                assertEquals(2, backend.workers.size)
                verify(backend.workers.last().pusher).start()
            } finally {
                backend.pusher.stop()
            }
        }
    }

    @Test
    fun repeatedConfigurationAndDuplicateIdsDoNotCreateExtraWorkers() {
        Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { dispatcher ->
            val backend = newBackend(dispatcher, limit = 2)
            try {
                backend.pusher.start()
                backend.pusher.updateFolders(listOf("a", "a", "b"))
                backend.pusher.updateFolders(listOf("a", "b"))
                assertEquals(2, backend.workers.size)
                for (worker in backend.workers) verify(worker.pusher).start()
                backend.pusher.updateFolders(listOf("b"))
                verify(backend.workers.first().pusher).stop()
                verify(backend.workers.last().pusher, never()).stop()
            } finally {
                backend.pusher.stop()
            }
        }
    }

    private fun folderPusher(power: PowerManager, callback: ImapPusherCallback) = ImapFolderPusher(
        imapStore = mock(),
        powerManager = power,
        idleRefreshManager = mock(),
        callback = callback,
        accountName = "Synthetic Account",
        folderServerId = "synthetic-folder",
        idleRefreshTimeoutProvider = object : IdleRefreshTimeoutProvider {
            override val idleRefreshTimeoutMs = 900_000L
        },
    )

    private fun newBackend(dispatcher: CoroutineDispatcher, limit: Int = 1): TestBackend {
        val callback = mock<BackendPusherCallback>()
        val idleRefresh = mock<IdleRefreshManager>()
        val workers = mutableListOf<TestWorker>()
        val pusher = ImapBackendPusher(
            imapStore = mock<ImapStore>(),
            powerManager = mock(),
            idleRefreshManager = idleRefresh,
            pushConfigProvider = object : ImapPushConfigProvider {
                override val maxPushFoldersFlow = flowOf(limit)
                override val idleRefreshMinutesFlow = flowOf(15)
            },
            callback = callback,
            accountName = "Synthetic Account",
            backgroundDispatcher = dispatcher,
            folderPusherFactory = { _, folderCallback ->
                mock<ImapFolderPusher>().also { workers += TestWorker(it, folderCallback) }
            },
        )
        pusher.start()
        runBlocking { withContext(dispatcher) {} }
        return TestBackend(pusher, workers, callback, idleRefresh)
    }

    private data class TestBackend(
        val pusher: ImapBackendPusher,
        val workers: List<TestWorker>,
        val callback: BackendPusherCallback,
        val idleRefresh: IdleRefreshManager,
    )

    private data class TestWorker(val pusher: ImapFolderPusher, val callback: ImapPusherCallback)
}
