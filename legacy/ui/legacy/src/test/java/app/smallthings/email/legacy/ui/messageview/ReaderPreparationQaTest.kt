package app.smallthings.email.legacy.ui.messageview

import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.core.android.common.view.ReaderHandlerQaTiming
import app.smallthings.email.feature.account.AccountIdFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class ReaderPreparationQaTest {
    private val account = AccountIdFactory.create()
    private val plain = MessageReference(account, 1, "plain")
    private val html = MessageReference(account, 1, "html")
    private val window = Any()

    @Test
    fun `only the owned new row press contributes to the sealed terminal`() {
        val preparation = ReaderPressPreparationQa(plain, window)
        assertNull(preparation.begin(html, window))
        assertNull(preparation.begin(plain, Any()))
        val earlier = assertNotNull(preparation.begin(plain, window))
        val latest = assertNotNull(preparation.begin(plain, window))
        latest.spare = ReaderPressPreparationQa.Spare.READY
        latest.decode.requested()
        latest.decode.started()
        val transfer = assertNotNull(preparation.forTransfer(plain))
        transfer.generation = 7L
        transfer.noteHandoff(ReaderPressPreparationQa.Transfer.PENDING, currentGeneration = 8L)
        transfer.lease = ReaderPressPreparationQa.Lease.DISCARDED
        earlier.decode.finished(true)
        latest.decode.cancelled()

        val receipt = preparation.receipt(ReaderHandlerQaTiming.PressState.NO_LEASE, existing = false)

        assertTrue("rowSpare=READY" in receipt)
        assertTrue("rowWorkerEnteredAtStatus=true" in receipt)
        assertTrue("rowDecodeAtStatus=CANCELLED" in receipt)
        assertTrue("rowAtTransfer=RUNNING" in receipt)
        assertTrue("rowTransfer=PENDING" in receipt)
        assertTrue("rowSourceAtTransfer=REPLACED" in receipt)
        assertTrue("rowLease=DISCARDED" in receipt)
        assertTrue("rowCancel=SCOPE_CANCELLED" in receipt)
        latest.decode.finished(true)
        assertNull(preparation.forTransfer(plain))
        assertNull(preparation.begin(plain, window))
        assertEquals(receipt, preparation.receipt(null, existing = true))
    }

    @Test
    fun `worker cancellation keeps the swipe release snapshot coherent`() {
        val timing = ReaderPagerQaTiming(plain, html, 0L, 100L, 100L, window)
        val decode = ReaderDecodeQa()
        timing.preparation.decode = decode
        decode.requested()
        val entered = CountDownLatch(1)
        val cancel = CountDownLatch(1)
        val worker = thread(isDaemon = true) {
            decode.started()
            entered.countDown()
            if (cancel.await(5, TimeUnit.SECONDS)) decode.cancelled()
        }
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            timing.preparation.noteUp(ReaderSwipePreparationQa.Renderer.NONE)
        } finally {
            cancel.countDown()
            worker.join(5_000)
        }
        assertTrue(!worker.isAlive)
        decode.finished(true)
        val receipt = timing.preparationReceipt(existing = false)
        assertTrue("swipeDecodeAtUp=RUNNING" in receipt)
        assertTrue("swipeWorkerEnteredAtUp=true" in receipt)
        assertTrue("swipeDecodeAtStatus=CANCELLED" in receipt)
        assertTrue("swipeWorkerEnteredAtStatus=true" in receipt)
    }

    @Test
    fun `swipe prepares independently of an older arm and records unconfirmed promotion after adoption`() {
        val earlier = ReaderPagerQaTiming(plain, html, 0L, 100L, 100L, window)
        val current = ReaderPagerQaTiming(plain, html, 0L, 100L, 100L, window)
        earlier.preparation.forecastExit = ReaderSwipePreparationQa.ForecastExit.CANCELLED
        earlier.fail(ReaderPagerQaTiming.Failure.INTERRUPTED)
        assertNull(earlier.preparationForTarget(html, window))
        assertNull(current.preparationForTarget(plain, window))
        assertNull(current.preparationForTarget(html, Any()))
        assertSame(current.preparation, current.preparationForTarget(html, window))
        current.preparation.path = ReaderSwipePreparationQa.Path.MOUNTED
        val oldCache = current.preparation.beginCache()
        val activeCache = current.preparation.beginCache()
        activeCache.status = ReaderSwipePreparationQa.Cache.PREPARED
        oldCache.status = ReaderSwipePreparationQa.Cache.CANCELLED
        current.preparation.noteUp(ReaderSwipePreparationQa.Renderer.FENCED)
        current.preparation.lease = ReaderSwipePreparationQa.Lease.ADOPTED
        current.preparation.promotion = ReaderSwipePreparationQa.Promotion.RESERVED

        val ready = current.preparationReceipt(existing = false)

        assertTrue("swipeForecastExit=NONE" in ready)
        assertTrue("swipePath=MOUNTED" in ready)
        assertTrue("swipeAtUp=FENCED" in ready)
        assertTrue("swipeLease=ADOPTED" in ready)
        assertTrue("swipeCache=PREPARED" in ready)
        assertTrue("swipePromotion=RESERVED_UNCONFIRMED" in ready)
        assertTrue("swipeForecastExit=CANCELLED" in earlier.preparationReceipt(existing = false))
        current.preparation.path = ReaderSwipePreparationQa.Path.NO_SPARE
        assertEquals(ready, current.preparationReceipt(existing = true))
    }
}
