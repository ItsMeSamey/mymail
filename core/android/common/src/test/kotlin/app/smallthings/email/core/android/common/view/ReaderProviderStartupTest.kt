package app.smallthings.email.core.android.common.view

import java.lang.ref.WeakReference
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderProviderStartupTest {
    @Test fun blockedRawObserverCannotReorderOppositeProviderOutcomes() {
        for (first in listOf(false, true)) {
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            val main = LinkedBlockingQueue<() -> Unit>()
            val results = mutableListOf<Boolean>()
            val report = postFirstProviderOutcome({ main.add(it) }) { results += it }
            val trace = ReaderOpenQaTrace.Trace(null) { _, phase, _, _, _ ->
                if (phase == "first") {
                    entered.countDown()
                    check(release.await(5, TimeUnit.SECONDS))
                    error("synthetic observer exception")
                }
            }
            val worker = FutureTask<Unit> {
                trace.observeProviderDispatch("first") { report(first) }
            }
            Thread(worker).start()
            try {
                assertTrue(entered.await(5, TimeUnit.SECONDS))
                trace.observeProviderDispatch("second") { report(!first) }
                while (true) (main.poll() ?: break).invoke()
                assertEquals(listOf(first), results)
            } finally {
                release.countDown()
                worker.get(5, TimeUnit.SECONDS)
            }
            assertTrue(main.isEmpty())
        }
    }

    @Test fun earlyBackgroundRequestRunsOnceWithoutAdmittingFullReadiness() {
        val provider = ReaderProviderStartup()
        var backgroundStarts = 0
        repeat(2) { provider.requestBackgroundTasks { backgroundStarts++ } }
        assertEquals(1, backgroundStarts)
        assertEquals(false, provider.ready)

        val results = mutableListOf<Boolean>()
        lateinit var complete: (Boolean) -> Unit
        provider.request({ results += it }) { complete = it }
        assertEquals(emptyList<Boolean>(), results)
        complete(true)
        assertEquals(listOf(true), results)
    }

    @Test fun restoredReaderAlreadyStartingProviderSkipsOptionalBackgroundRequest() {
        val provider = ReaderProviderStartup()
        lateinit var complete: (Boolean) -> Unit
        provider.request(null) { complete = it }
        provider.requestBackgroundTasks { error("full startup already requested") }
        complete(true)
        provider.requestBackgroundTasks { error("full startup already complete") }
    }

    @Test fun sharedRequestDeliversEachLiveOwnerExactlyOnce() {
        val provider = ReaderProviderStartup()
        lateinit var finish: (Boolean) -> Unit
        val results = mutableListOf<String>()
        val first = Any()
        val second = Any()
        val notify = { who: Any, success: Boolean ->
            results += "${if (who === first) "first" else "second"}:$success"
        }
        provider.request(weakProviderListener(WeakReference(first), notify)) { finish = it }
        provider.request(weakProviderListener(WeakReference(second), notify)) { error("duplicate start") }
        finish(true)
        finish(false)
        provider.request({ results += "late:$it" }) { error("provider already ready") }
        assertEquals(listOf("first:true", "second:true", "late:true"), results)
    }

    @Test fun canceledAndCollectedOwnersAreSkippedAndFailureAllowsExplicitRetry() {
        val provider = ReaderProviderStartup()
        lateinit var firstFinish: (Boolean) -> Unit
        lateinit var retryFinish: (Boolean) -> Unit
        val events = mutableListOf<Boolean>()
        val cancel = provider.request({ error("canceled callback") }) { firstFinish = it }
        val owner = WeakReference(Any())
        provider.request(weakProviderListener(owner) { _, _ -> error("owner was released") }) { error("duplicate start") }
        provider.request({ events += it }) { error("duplicate start") }
        cancel()
        owner.clear()
        firstFinish(false)
        assertEquals(listOf(false), events)
        provider.request({ events += it }) { retryFinish = it }
        firstFinish(true)
        retryFinish(true)
        retryFinish(false)
        assertEquals(listOf(false, true), events)
    }

    @Test fun bootstrapThrowWithoutAnOutcomeLeavesAnExistingTicketWaiting() {
        val provider = ReaderProviderStartup()
        var starts = 0
        val queued = mutableListOf<Runnable>()
        val rawExecutor = Executor { queued += it }
        provider.request({ error("unreported outcome") }) {
            starts++
            rawExecutor.execute { throw IllegalStateException("provider lookup failed") }
        }
        try {
            queued.single().run()
            error("lookup should have thrown")
        } catch (error: IllegalStateException) {
            assertEquals("provider lookup failed", error.message)
        }
        provider.request(null) { starts++ }
        assertEquals(1, starts)
        assertEquals(false, provider.ready)
    }

    @Test fun failedBootstrapDeliversOneMainOutcomeAndPermitsANewAttempt() {
        val provider = ReaderProviderStartup()
        val queued = mutableListOf<Runnable>()
        val main = mutableListOf<() -> Unit>()
        val results = mutableListOf<Boolean>()
        val notifications = mutableListOf<Boolean>()
        lateinit var lateReceiver: (Boolean) -> Unit
        provider.request({ results += it }) { finish ->
            lateReceiver = postFirstProviderOutcome({ main += it }) {
                notifications += it
                finish(it)
            }
            val executor = ReaderProviderBootstrapExecutor(Executor { queued += it }) { lateReceiver(false) }
            executor.execute { throw IllegalStateException("provider lookup failed") }
        }
        val cancel = provider.request({ error("retired owner") }) { error("duplicate bootstrap") }
        cancel()
        queued.single().run()
        assertEquals(emptyList<Boolean>(), results)
        main.removeAt(0).invoke()
        assertEquals(listOf(false), results)
        assertEquals(false, provider.ready)
        lateinit var retry: (Boolean) -> Unit
        provider.request({ results += it }) { retry = it }
        lateReceiver(true)
        main.removeAt(0).invoke()
        assertEquals(listOf(false), notifications)
        assertEquals(false, provider.ready)
        retry(true)
        assertEquals(listOf(false, true), results)
    }

    @Test fun rejectedOptionalSubmissionDoesNotPreventFullProviderRequest() {
        val provider = ReaderProviderStartup()
        var rejected = 0
        provider.requestBackgroundTasks {
            val executor = ReaderProviderBootstrapExecutor(Executor { throw RejectedExecutionException() }) { rejected++ }
            executor.execute { error("rejected work ran") }
        }
        provider.requestBackgroundTasks { error("repeated optional hint") }
        assertEquals(1, rejected)
        assertEquals(false, provider.ready)
        provider.request(null) { it(true) }
        assertEquals(true, provider.ready)
    }

    @Test fun executorPreservesFailureOfLaterProviderWorkAndFatalBootstrapErrors() {
        val tasks = mutableListOf<Runnable>()
        val executor = ReaderProviderBootstrapExecutor(Executor { tasks += it }) { error("unexpected failure signal") }
        val fatal = LinkageError("fatal bootstrap")
        executor.execute { throw fatal }
        val later = IllegalStateException("later task")
        executor.execute { throw later }
        assertEquals(fatal, runCatching { tasks.first().run() }.exceptionOrNull())
        assertEquals(later, runCatching { tasks.last().run() }.exceptionOrNull())
    }
}
