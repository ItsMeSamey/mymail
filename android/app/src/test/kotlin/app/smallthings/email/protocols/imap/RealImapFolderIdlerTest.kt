package app.smallthings.email.legacy.mail.store.imap

import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.hasMessage
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isGreaterThan
import assertk.assertions.isInstanceOf
import assertk.assertions.isTrue
import app.smallthings.email.legacy.mail.AuthenticationFailedException
import app.smallthings.email.core.common.exception.MessagingException
import java.io.IOException
import java.net.SocketException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import net.thunderbird.components.core.logging.testing.TestLogger
import app.smallthings.email.legacy.logging.Log
import org.junit.Before
import org.junit.Test

private const val FOLDER_SERVER_ID = "folder"
private const val TEST_TIMEOUT_SECONDS = 5L
private const val IDLE_TIMEOUT_MS = 28 * 60 * 1000L

class RealImapFolderIdlerTest {
    private val idleRefreshManager = TestIdleRefreshManager()
    private val wakeLock = TestWakeLock(timeoutSeconds = TEST_TIMEOUT_SECONDS, isHeld = true)
    private val imapConnection = TestImapConnection(timeout = TEST_TIMEOUT_SECONDS)
    private val imapFolder = TestImapFolder(FOLDER_SERVER_ID, imapConnection)
    private val imapStore = TestImapStore(imapFolder)
    private val idleRefreshTimeoutProvider = object : IdleRefreshTimeoutProvider {
        override val idleRefreshTimeoutMs = IDLE_TIMEOUT_MS
    }
    private val idler = RealImapFolderIdler(
        idleRefreshManager,
        wakeLock,
        imapStore,
        imapStore,
        FOLDER_SERVER_ID,
        idleRefreshTimeoutProvider,
    )

    @Before
    fun setUp() {
        Log.logger = TestLogger()
    }

    @Test
    fun `new message during IDLE`() {
        val latch = CountDownLatch(1)

        thread {
            val idleResult = idler.idle()

            assertThat(idleResult).isEqualTo(IdleResult.SYNC)
            latch.countDown()
        }

        imapConnection.waitForCommand("IDLE")
        imapConnection.enqueueContinuationServerResponse()
        imapConnection.enqueueUntaggedServerResponse("1 EXISTS")
        imapConnection.waitForCommand("DONE")
        imapConnection.enqueueTaggedServerResponse("OK")

        latch.awaitWithTimeout()
        assertThat(imapFolder.isOpen).isFalse()
    }

    @Test
    fun `flag change during IDLE`() {
        val latch = CountDownLatch(1)

        thread {
            val idleResult = idler.idle()

            assertThat(idleResult).isEqualTo(IdleResult.SYNC)
            latch.countDown()
        }

        imapConnection.waitForCommand("IDLE")
        imapConnection.enqueueContinuationServerResponse()
        imapConnection.enqueueUntaggedServerResponse("42 FETCH (FLAGS (\\Seen))")
        imapConnection.waitForCommand("DONE")
        imapConnection.enqueueTaggedServerResponse("OK")

        latch.awaitWithTimeout()
        assertThat(imapFolder.isOpen).isFalse()
    }

    @Test
    fun `expunge during IDLE`() {
        val latch = CountDownLatch(1)

        thread {
            val idleResult = idler.idle()

            assertThat(idleResult).isEqualTo(IdleResult.SYNC)
            latch.countDown()
        }

        imapConnection.waitForCommand("IDLE")
        imapConnection.enqueueContinuationServerResponse()
        imapConnection.enqueueUntaggedServerResponse("23 EXPUNGE")
        imapConnection.waitForCommand("DONE")
        imapConnection.enqueueTaggedServerResponse("OK")

        latch.awaitWithTimeout()
        assertThat(imapFolder.isOpen).isFalse()
    }

    @Test
    fun `refresh IDLE connection`() {
        val latch = CountDownLatch(1)

        thread {
            val idleResult = idler.idle()

            assertThat(idleResult).isEqualTo(IdleResult.SYNC)
            latch.countDown()
        }

        imapConnection.waitForCommand("IDLE")
        assertThat(wakeLock.isHeld).isTrue()
        imapConnection.enqueueContinuationServerResponse()
        wakeLock.waitForRelease()
        idleRefreshManager.resetTimers()
        imapConnection.waitForCommand("DONE")
        imapConnection.enqueueTaggedServerResponse("OK")

        imapConnection.waitForCommand("IDLE")
        assertThat(wakeLock.isHeld).isTrue()
        imapConnection.enqueueContinuationServerResponse()
        wakeLock.waitForRelease()
        imapConnection.enqueueUntaggedServerResponse("1 EXISTS")
        imapConnection.waitForCommand("DONE")
        imapConnection.enqueueTaggedServerResponse("OK")

        latch.awaitWithTimeout()
        assertThat(imapFolder.isOpen).isFalse()
        assertThat(wakeLock.isHeld).isTrue()
    }

    @Test
    fun `stop ImapFolderIdler while IDLE`() {
        val latch = CountDownLatch(1)

        thread {
            val idleResult = idler.idle()

            assertThat(idleResult).isEqualTo(IdleResult.STOPPED)
            latch.countDown()
        }

        imapConnection.waitForCommand("IDLE")
        imapConnection.enqueueContinuationServerResponse()
        wakeLock.waitForRelease()
        idler.stop()
        imapConnection.waitForCommand("DONE")
        imapConnection.enqueueTaggedServerResponse("OK")

        latch.awaitWithTimeout()
        assertThat(imapFolder.isOpen).isFalse()
    }

    @Test
    fun `stop stays terminal while selected folder is opening`() {
        val opening = CountDownLatch(1)
        val finishOpen = CountDownLatch(1)
        val folder = object : TestImapFolder(FOLDER_SERVER_ID, imapConnection) {
            override fun open(mode: OpenMode) {
                opening.countDown()
                finishOpen.awaitWithTimeout()
                super.open(mode)
            }
        }
        val store = TestImapStore(folder)
        val delayed = RealImapFolderIdler(
            idleRefreshManager, wakeLock, store, store, FOLDER_SERVER_ID, idleRefreshTimeoutProvider,
        )
        val result = FutureTask { delayed.idle() }
        val worker = thread(isDaemon = true, block = result::run)
        try {
            opening.awaitWithTimeout()
            delayed.stop()
            finishOpen.countDown()
            assertThat(result.get(TEST_TIMEOUT_SECONDS, TimeUnit.SECONDS)).isEqualTo(IdleResult.STOPPED)
        } finally {
            finishOpen.countDown()
            result.cancel(true)
            worker.join(TimeUnit.SECONDS.toMillis(TEST_TIMEOUT_SECONDS))
        }
        assertThat(folder.isOpen).isFalse()
    }

    @Test
    fun `stop before continuation defers DONE until the server is ready`() {
        val done = CountDownLatch(1)
        val connection = object : TestImapConnection(TEST_TIMEOUT_SECONDS) {
            override fun sendContinuation(continuation: String) {
                super.sendContinuation(continuation)
                done.countDown()
            }
        }
        val store = TestImapStore(TestImapFolder(FOLDER_SERVER_ID, connection))
        val waiting = RealImapFolderIdler(
            idleRefreshManager, wakeLock, store, store, FOLDER_SERVER_ID, idleRefreshTimeoutProvider,
        )
        val result = FutureTask { waiting.idle() }
        val worker = thread(isDaemon = true, block = result::run)
        try {
            connection.waitForCommand("IDLE")
            waiting.stop()
            assertThat(done.count).isEqualTo(1L)
            connection.enqueueContinuationServerResponse()
            done.awaitWithTimeout()
            connection.enqueueTaggedServerResponse("OK")
            assertThat(result.get(TEST_TIMEOUT_SECONDS, TimeUnit.SECONDS)).isEqualTo(IdleResult.STOPPED)
        } finally {
            result.cancel(true)
            worker.join(TimeUnit.SECONDS.toMillis(TEST_TIMEOUT_SECONDS))
        }
    }

    @Test
    fun `stop during return of a failed IDLE connection does not send DONE`() {
        val closing = CountDownLatch(1)
        val releaseClose = CountDownLatch(1)
        val commands = AtomicInteger()
        val connection = object : TestImapConnection(TEST_TIMEOUT_SECONDS) {
            override fun sendContinuation(continuation: String) {
                commands.incrementAndGet()
                super.sendContinuation(continuation)
            }
        }
        val folder = object : TestImapFolder(FOLDER_SERVER_ID, connection) {
            override fun close() {
                closing.countDown()
                releaseClose.awaitWithTimeout()
                super.close()
            }
        }
        val store = TestImapStore(folder)
        val failing = RealImapFolderIdler(
            idleRefreshManager, wakeLock, store, store, FOLDER_SERVER_ID, idleRefreshTimeoutProvider,
        )
        val result = FutureTask { failing.idle() }
        val worker = thread(isDaemon = true, block = result::run)
        try {
            connection.waitForCommand("IDLE")
            connection.enqueueContinuationServerResponse()
            wakeLock.waitForRelease()
            connection.enqueueTaggedServerResponse("NO")
            closing.awaitWithTimeout()
            failing.stop()
            assertThat(commands.get()).isEqualTo(0)
        } finally {
            releaseClose.countDown()
            worker.join(TimeUnit.SECONDS.toMillis(TEST_TIMEOUT_SECONDS))
            result.cancel(true)
        }
        val failure = runCatching { result.get(TEST_TIMEOUT_SECONDS, TimeUnit.SECONDS) }.exceptionOrNull()
        assertThat(checkNotNull(failure)).isInstanceOf<ExecutionException>()
        assertThat(checkNotNull(failure.cause)).isInstanceOf<MessagingException>()
    }

    @Test
    fun `an old timer cannot send DONE in a subsequent idle round`() {
        val doneCount = AtomicInteger()
        val arms = java.util.concurrent.LinkedBlockingQueue<() -> Unit>()
        val connection = object : TestImapConnection(TEST_TIMEOUT_SECONDS) {
            override fun sendContinuation(continuation: String) {
                doneCount.incrementAndGet()
                super.sendContinuation(continuation)
            }
        }
        val clock = object : IdleRefreshManager {
            override fun startTimer(timeout: Long, callback: () -> Unit): IdleRefreshTimer {
                arms.add(callback)
                return TestIdleRefreshTimer(timeout, callback)
            }
            override fun resetTimers() = Unit
        }
        val store = TestImapStore(TestImapFolder(FOLDER_SERVER_ID, connection))
        val owner = RealImapFolderIdler(clock, wakeLock, store, store, FOLDER_SERVER_ID, idleRefreshTimeoutProvider)
        val result = FutureTask { owner.idle() }
        val worker = thread(isDaemon = true, block = result::run)
        try {
            connection.waitForCommand("IDLE")
            connection.enqueueContinuationServerResponse()
            val retired = checkNotNull(arms.poll(TEST_TIMEOUT_SECONDS, TimeUnit.SECONDS))
            owner.refresh()
            connection.waitForCommand("DONE")
            connection.enqueueTaggedServerResponse("OK")
            connection.waitForCommand("IDLE")
            connection.enqueueContinuationServerResponse()
            checkNotNull(arms.poll(TEST_TIMEOUT_SECONDS, TimeUnit.SECONDS))
            retired()
            assertThat(doneCount.get()).isEqualTo(1)
            owner.stop()
            connection.waitForCommand("DONE")
            connection.enqueueTaggedServerResponse("OK")
            assertThat(result.get(TEST_TIMEOUT_SECONDS, TimeUnit.SECONDS)).isEqualTo(IdleResult.STOPPED)
        } finally {
            result.cancel(true)
            worker.join(TimeUnit.SECONDS.toMillis(TEST_TIMEOUT_SECONDS))
        }
    }

    @Test
    fun `idle refresh timeout`() {
        val latch = CountDownLatch(1)

        thread {
            val idleResult = idler.idle()

            assertThat(idleResult).isEqualTo(IdleResult.STOPPED)
            latch.countDown()
        }

        imapConnection.waitForCommand("IDLE")
        imapConnection.enqueueContinuationServerResponse()
        wakeLock.waitForRelease()
        assertThat(idleRefreshManager.getTimeoutValue()).isEqualTo(IDLE_TIMEOUT_MS)
        idler.stop()
        imapConnection.waitForCommand("DONE")
        imapConnection.enqueueTaggedServerResponse("OK")

        latch.awaitWithTimeout()
        assertThat(imapFolder.isOpen).isFalse()
    }

    @Test
    fun `socket read timeouts`() {
        val latch = CountDownLatch(1)

        thread {
            val idleResult = idler.idle()

            assertThat(idleResult).isEqualTo(IdleResult.STOPPED)
            latch.countDown()
        }

        imapConnection.waitForCommand("IDLE")
        imapConnection.enqueueContinuationServerResponse()
        wakeLock.waitForRelease()
        assertThat(imapConnection.currentSocketReadTimeout).isGreaterThan(IDLE_TIMEOUT_MS.toInt())
        idler.stop()
        imapConnection.waitForCommand("DONE")
        assertThat(imapConnection.currentSocketReadTimeout).isEqualTo(imapConnection.defaultSocketReadTimeout)
        imapConnection.enqueueTaggedServerResponse("OK")

        latch.awaitWithTimeout()
        assertThat(imapFolder.isOpen).isFalse()
    }

    @Test
    fun `IDLE not supported`() {
        val latch = CountDownLatch(1)
        imapConnection.setIdleNotSupported()

        thread {
            val idleResult = idler.idle()

            assertThat(idleResult).isEqualTo(IdleResult.NOT_SUPPORTED)
            latch.countDown()
        }

        latch.awaitWithTimeout()
        assertThat(imapFolder.isOpen).isFalse()
    }

    @Test
    fun `authentication error`() {
        val latch = CountDownLatch(1)
        imapFolder.throwOnOpen { throw AuthenticationFailedException("Authentication failure for test") }

        thread {
            assertFailure {
                idler.idle()
            }.isInstanceOf<AuthenticationFailedException>()
                .hasMessage("Authentication failure for test")

            latch.countDown()
        }

        latch.awaitWithTimeout()
        assertThat(imapFolder.isOpen).isFalse()
    }

    @Test
    fun `network error on folder open`() {
        val latch = CountDownLatch(1)
        imapFolder.throwOnOpen { throw IOException("I/O error for test") }

        thread {
            assertFailure {
                idler.idle()
            }.isInstanceOf<IOException>()
                .hasMessage("I/O error for test")

            latch.countDown()
        }

        latch.awaitWithTimeout()
        assertThat(imapFolder.isOpen).isFalse()
    }

    @Test
    fun `network error on IDLE`() {
        val latch = CountDownLatch(1)

        thread {
            assertFailure {
                idler.idle()
            }.isInstanceOf<IOException>()
                .hasMessage("Socket closed during IDLE")

            latch.countDown()
        }

        imapConnection.waitForCommand("IDLE")
        imapConnection.enqueueContinuationServerResponse()
        imapConnection.waitForBlockingRead()
        imapConnection.throwOnRead { throw SocketException("Socket closed during IDLE") }

        latch.awaitWithTimeout()
        assertThat(imapFolder.isOpen).isFalse()
    }

    @Test
    fun `NO response to IDLE command`() {
        val latch = CountDownLatch(1)

        thread {
            val idleResult = idler.idle()

            assertThat(idleResult).isEqualTo(IdleResult.NOT_SUPPORTED)
            latch.countDown()
        }

        imapConnection.waitForCommand("IDLE")
        imapConnection.enqueueTaggedServerResponse("NO")

        latch.awaitWithTimeout()
        assertThat(imapFolder.isOpen).isFalse()
    }

    @Test
    fun `irrelevant untagged response to IDLE command before continuation request`() {
        val latch = CountDownLatch(1)

        thread {
            val idleResult = idler.idle()

            assertThat(idleResult).isEqualTo(IdleResult.STOPPED)
            latch.countDown()
        }

        imapConnection.waitForCommand("IDLE")
        imapConnection.enqueueUntaggedServerResponse("OK irrelevant")
        imapConnection.enqueueContinuationServerResponse()

        wakeLock.waitForRelease()
        idler.stop()
        imapConnection.waitForCommand("DONE")
        imapConnection.enqueueTaggedServerResponse("OK")
        latch.awaitWithTimeout()
    }

    @Test
    fun `relevant untagged response to IDLE command before continuation request`() {
        val latch = CountDownLatch(1)

        thread {
            val idleResult = idler.idle()

            assertThat(idleResult).isEqualTo(IdleResult.SYNC)
            latch.countDown()
        }

        imapConnection.waitForCommand("IDLE")
        imapConnection.enqueueUntaggedServerResponse("1 EXISTS")
        imapConnection.enqueueContinuationServerResponse()
        imapConnection.waitForCommand("DONE")
        imapConnection.enqueueTaggedServerResponse("OK")
        latch.awaitWithTimeout()
    }
}

private fun CountDownLatch.awaitWithTimeout() {
    assertThat(await(TEST_TIMEOUT_SECONDS, TimeUnit.SECONDS), "Test timed out").isTrue()
}
