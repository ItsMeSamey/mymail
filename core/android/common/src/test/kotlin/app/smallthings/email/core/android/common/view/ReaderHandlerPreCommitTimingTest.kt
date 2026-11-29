package app.smallthings.email.core.android.common.view

import java.util.function.BooleanSupplier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class ReaderHandlerPreCommitTimingTest {
    @Test
    fun freshDocumentKeepsJoinedSubmitAndFenceRequest() {
        val sample = Sample()
        sample.timing.notePressedAdoption(ReaderHandlerQaTiming.PressState.ADOPTED_PENDING)
        sample.submit()
        val phases = checkNotNull(sample.finish().preCommit)
        assertEquals(120L, phases.sourceNanos)
        assertEquals(ReaderHandlerQaTiming.SubmitState.FRESH, phases.submitState)
        assertEquals(130L, phases.submitEnteredNanos)
        assertEquals(140L, phases.submitReturnedNanos)
        assertEquals(ReaderHandlerQaTiming.PressState.ADOPTED_PENDING, phases.press)
        assertEquals(sample.request, phases.fenceRequest)
        assertFalse(sample.timing.preCommitActive)
    }

    @Test
    fun existingDocumentHasNoSubmit() {
        val phases = checkNotNull(Sample().finish(existing = true).preCommit)
        assertEquals(ReaderHandlerQaTiming.SubmitState.EXISTING, phases.submitState)
        assertNull(phases.submitEnteredNanos)
        assertNull(phases.submitReturnedNanos)
    }

    @Test
    fun stalePreloadSerialWindowAndUrlCannotSupplySubmit() {
        listOf(8L to 2, 7L to 3).forEach { (serial, attach) ->
            val sample = Sample()
            sample.submit(serial = serial, attach = attach)
            assertUnknownSubmit(sample)
        }
        Sample().also { it.submit(url = "stale"); assertUnknownSubmit(it) }
        Sample().also { it.submit(owned = false); assertUnknownSubmit(it) }
    }

    @Test
    fun duplicateAndOutOfOrderSubmitCannotSupplySpan() {
        Sample().also { it.submit(); it.submit(); assertUnknownSubmit(it) }
        Sample().also { it.submit(entered = 119); assertUnknownSubmit(it) }
        Sample().also { it.submit(returned = 170); assertUnknownSubmit(it) }
        assertUnknownSubmit(Sample())
    }

    @Test
    fun replacedSourceAndDocumentKeepTimingUnknown() {
        val staleSource = Sample()
        staleSource.currentSource = false
        staleSource.commit()
        assertEquals(ReaderHandlerQaTiming.Result.Unknown(ReaderHandlerQaTiming.Reason.SOURCE_REPLACED), staleSource.timing.result)
        val replaced = Sample()
        assertNull(replaced.timing.beginDocument(5, Any(), Any(), Any(), "other", null))
        assertEquals(ReaderHandlerQaTiming.Result.Unknown(ReaderHandlerQaTiming.Reason.DOCUMENT_REPLACED), replaced.timing.result)
    }

    @Test
    fun standardAttemptDoesNotReadPhaseClock() {
        val sample = Sample(capture = false)
        sample.submit()
        assertNull(sample.finish().preCommit)
        assertEquals(0, sample.clockReads)
    }

    private fun assertUnknownSubmit(sample: Sample) {
        val phases = checkNotNull(sample.finish().preCommit)
        assertEquals(ReaderHandlerQaTiming.SubmitState.UNKNOWN, phases.submitState)
        assertNull(phases.submitEnteredNanos)
        assertNull(phases.submitReturnedNanos)
    }

    private class Sample(capture: Boolean = true) {
        private val token = Any()
        var currentSource = true
        var clockReads = 0
        val timing = ReaderHandlerQaTiming("plain", 100, 100, token, capture) { clockReads++; 120L }
        val request = ReaderHandlerQaTiming.FenceRequest(155, 4, false, true, true, true)
        private val info = Any()
        private val document: ReaderHandlerQaTiming.Document

        init {
            check(timing.routeCreated("plain") { true })
            timing.sourceDelivered(info, 1, 1, BooleanSupplier { currentSource })
            document = checkNotNull(timing.beginDocument(4, Any(), Any(), info, "body", null))
        }

        fun submit(serial: Long = 7, attach: Int = 2, url: String = "selected", entered: Long = 130,
                   returned: Long = 140, owned: Boolean = true) {
            timing.noteSelectedSubmit(document, serial, attach, url, entered, returned, owned)
        }

        fun commit(existing: Boolean = false) {
            timing.documentCommitted(document, 7, 2, 1, "selected", existing, 150, true)
        }

        fun finish(existing: Boolean = false): ReaderHandlerQaTiming.Result.Qualified {
            commit(existing)
            timing.noteFenceRequest(document, request)
            timing.visualFenceAccepted(document, 7, 2, 1, "selected", existing, 170, 172, true, true, true)
            return timing.result as ReaderHandlerQaTiming.Result.Qualified
        }
    }
}
