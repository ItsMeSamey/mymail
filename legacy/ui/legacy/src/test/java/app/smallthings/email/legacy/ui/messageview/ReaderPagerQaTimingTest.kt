package app.smallthings.email.legacy.ui.messageview

import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.core.android.common.view.ReaderHandlerQaTiming
import app.smallthings.email.feature.account.AccountIdFactory
import java.util.function.BooleanSupplier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReaderPagerQaTimingTest {
    private val account = AccountIdFactory.of("9055bbcc-2841-43ea-8747-b519a5ce5df9")
    private val plain = MessageReference(account, 10L, "reader-qa-plain")
    private val html = MessageReference(account, 10L, "reader-qa-html")
    private val window = Any()

    @Test
    fun ownedDragUpThenSelectedCommitAndFence() {
        val swipe = drag()
        val trace = checkNotNull(swipe.select(html, 23) { true })
        assertEquals(ReaderPagerQaTiming.Release(20, false, 3), swipe.confirmedRelease())
        finish(trace)
        val result = trace.result as ReaderHandlerQaTiming.Result.Qualified
        assertEquals(20L, result.handlerNanos)
        assertEquals(34L, result.acceptedFenceNanos)
        assertNull(swipe.failure)
    }

    @Test
    fun earlierOrProgrammaticSelectionCannotMasqueradeAsAnOwnedUp() {
        val noUp = arm()
        noUp.touchDown()
        noUp.downReturned(true)
        noUp.dragStarted()
        assertNull(noUp.select(html, 23) { true })
        assertEquals(ReaderPagerQaTiming.Failure.UP_UNOWNED, noUp.failure)
        val early = drag()
        assertNull(early.select(html, 19) { true })
        assertEquals(ReaderPagerQaTiming.Failure.UP_UNOWNED, early.failure)
    }

    @Test
    fun wrongFixtureAndRetiredWindowFailClosed() {
        val wrong = drag()
        assertNull(wrong.select(plain, 23) { true })
        assertEquals(ReaderPagerQaTiming.Failure.WRONG_SELECTION, wrong.failure)
        val retired = drag()
        assertNull(retired.select(html, 23) { false })
        assertEquals(ReaderPagerQaTiming.Failure.INTERRUPTED, retired.failure)
    }

    @Test
    fun expiredAndInterruptedAttemptsNeverBecomeQualified() {
        val expired = arm()
        expired.expire(111)
        assertEquals(ReaderPagerQaTiming.Failure.ARM_EXPIRED, expired.failure)
        val active = drag()
        val trace = checkNotNull(active.select(html, 23) { true })
        active.fail(ReaderPagerQaTiming.Failure.INTERRUPTED)
        assertEquals(ReaderHandlerQaTiming.Result.Unknown(ReaderHandlerQaTiming.Reason.INTERRUPTED), trace.result)
    }

    @Test
    fun unhandledUpRejectsEvenAnAlreadyQualifiedProvisionalFence() {
        val swipe = beforeUp()
        val trace = checkNotNull(swipe.select(html, 18) { true })
        finish(trace)
        assertNull(swipe.resultForStatus(targetStillOwned = true))
        swipe.touchUp(false, 20)
        assertEquals(ReaderPagerQaTiming.Failure.UP_UNOWNED, swipe.failure)
        assertNull(swipe.confirmedRelease())
        assertNull(swipe.resultForStatus(targetStillOwned = true))
    }

    @Test
    fun handledReentrantSelectionUsesTheVerifiedPostChildOrigin() {
        val swipe = beforeUp()
        val trace = checkNotNull(swipe.select(html, 18) { true })
        finish(trace)
        assertNull(swipe.resultForStatus(targetStillOwned = true))
        swipe.touchUp(true, 20)
        assertEquals(ReaderPagerQaTiming.Release(20, true, -2), swipe.confirmedRelease())
        assertEquals(trace.result, swipe.resultForStatus(targetStillOwned = true))
        assertEquals(
            ReaderHandlerQaTiming.Result.Unknown(ReaderHandlerQaTiming.Reason.INTERRUPTED),
            swipe.resultForStatus(targetStillOwned = false),
        )
    }

    @Test
    fun swipeRequiresMatchingDirectionProgressAndSettlingTarget() {
        val noProgress = arm().apply {
            touchDown()
            downReturned(true)
            horizontalIntent(html)
            dragStarted()
            dispatchingUp(17)
            touchUp(true, 20)
        }
        assertEquals(ReaderPagerQaTiming.Failure.NOT_A_QUALIFIED_DRAG, noProgress.failure)
        val wrongDirection = arm().apply {
            touchDown()
            downReturned(true)
            horizontalIntent(plain)
        }
        assertEquals(ReaderPagerQaTiming.Failure.WRONG_SELECTION, wrongDirection.failure)
        val reversed = beforeUp().apply { dragProgress(html, 0.25f) }
        assertEquals(ReaderPagerQaTiming.Failure.NOT_A_QUALIFIED_DRAG, reversed.failure)
        val wrongSettling = beforeUp().apply { settlingTarget(plain) }
        assertEquals(ReaderPagerQaTiming.Failure.WRONG_SELECTION, wrongSettling.failure)
    }

    private fun finish(trace: ReaderHandlerQaTiming) {
        val source = Any()
        trace.sourceDelivered(source, 1, 1, BooleanSupplier { true })
        val document = checkNotNull(trace.beginDocument(1, Any(), Any(), source, "body", null))
        trace.documentCommitted(document, 2, 3, 1, "selected", false, 29, true)
        trace.visualFenceAccepted(document, 2, 3, 1, "selected", false, 32, 34, true, true, true)
    }

    private fun arm() = ReaderPagerQaTiming(plain, html, 10, 100, 30, window)
    private fun beforeUp() = arm().apply {
        touchDown()
        downReturned(true)
        horizontalIntent(html)
        dragStarted()
        dragProgress(html, 0.6f)
        dispatchingUp(17)
        settlingStarted()
        settlingTarget(html)
    }

    private fun drag() = beforeUp().apply { touchUp(true, 20) }
}
