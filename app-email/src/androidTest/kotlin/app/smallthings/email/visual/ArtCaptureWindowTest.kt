package app.smallthings.email.visual

import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Real watchdog clock arithmetic and exactly-once native-stop ownership, without an Android process or real tracing. */
class ArtCaptureWindowTest {
    @Test fun readerBudgetsShareOneDeadlineAndSettingsKeepTheirOriginalCap() {
        val ms = 1_000_000L
        fun window(startup: Long, elapsed: Long, reader: Boolean = true) =
            ArtCaptureWindow(100L, 100L + startup * ms, reader) { 100L + elapsed * ms }
        val observed = window(919, 919 + 10 + 935 + 5)
        assertTrue(observed.limitedByPostReturn)
        assertEquals(550 * ms, observed.remainingNanos())
        assertEquals(ArtCompletion.READY, observed.stop(ArtCompletion.READY) {}.completion)
        for (elapsed in listOf(2419L, 2420L)) {
            assertEquals(ArtCompletion.TIMEOUT, window(919, elapsed).stop(ArtCompletion.READY) {}.completion)
        }
        val slow = window(2000, 2750)
        assertFalse(slow.limitedByPostReturn)
        assertEquals(ArtCompletion.TIMEOUT, slow.stop(ArtCompletion.READY) {}.completion)
        assertEquals(0L, window(2751, 2751).remainingNanos())
        assertEquals(ArtCompletion.READY, window(1200, 1249, false).stop(ArtCompletion.READY) {}.completion)
        assertEquals(ArtCompletion.TIMEOUT, window(1200, 1250, false).stop(ArtCompletion.READY) {}.completion)
    }

    @Test fun preHomeWindowCountsStartupAgainstItsOwnFiveSecondCap() {
        var now = 4_000_000_000L
        val window = ArtCaptureWindow(0L, now, reader = true, preHome = true) { now }
        assertEquals(1_000_000_000L, window.remainingNanos())
        assertFalse(window.limitedByPostReturn)
        now = 5_000_000_000L
        assertEquals(ArtCompletion.TIMEOUT, window.stop(ArtCompletion.READY) {}.completion)
    }

    @Test fun watchdogAndFinishAtDeadlineShareOneNativeStopAndDiscard() {
        val window = ArtCaptureWindow(0L, 900_000_000L, true) { 2_400_000_000L }
        val calls = AtomicInteger()
        val workers = Executors.newFixedThreadPool(2)
        val ready = CountDownLatch(2)
        val start = CountDownLatch(1)
        try {
            val results = listOf(ArtCompletion.READY, ArtCompletion.TIMEOUT).map { request ->
                workers.submit(Callable {
                    ready.countDown()
                    check(start.await(2, TimeUnit.SECONDS))
                    window.stop(request) { calls.incrementAndGet() }
                })
            }
            check(ready.await(2, TimeUnit.SECONDS))
            start.countDown()
            val first = results[0].get(2, TimeUnit.SECONDS)
            assertSame(first, results[1].get(2, TimeUnit.SECONDS))
            assertEquals(ArtCompletion.TIMEOUT, first.completion)
            assertEquals(1, calls.get())
        } finally {
            start.countDown()
            workers.shutdownNow()
        }
    }

    @Test fun laterWatchdogCannotReclassifyAnOnTimeStop() {
        var now = 100L
        val window = ArtCaptureWindow(0L, 5L, true) { now }
        val success = window.stop(ArtCompletion.READY) {}
        now = window.deadline
        assertSame(success, window.stop(ArtCompletion.TIMEOUT) { error("second stop") })
        assertEquals(ArtCompletion.READY, success.completion)
    }
}
