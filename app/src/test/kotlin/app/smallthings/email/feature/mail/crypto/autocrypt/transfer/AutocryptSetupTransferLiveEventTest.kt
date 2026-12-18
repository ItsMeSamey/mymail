package app.smallthings.email.legacy.ui.endtoend

import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.legacy.controller.MessagingController
import app.smallthings.email.legacy.mail.Message
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

@OptIn(ExperimentalCoroutinesApi::class)
class AutocryptSetupTransferLiveEventTest : RobolectricTest() {
    @Test
    fun transportFailureDuringProgressBecomesAnErrorResult() = runTest {
        val controller = mock<MessagingController>()
        val account = AccountIdFactory.create()
        val message = mock<Message>()
        val failure = IllegalStateException("Synthetic transport failure")
        doThrow(failure).whenever(controller).sendMessageBlocking(account, message)
        val event = AutocryptSetupTransferLiveEvent(controller, this, StandardTestDispatcher(testScheduler))

        event.sendMessageAsync(account, AutocryptSetupMessage(message, mock()))
        runCurrent()
        assertNull(event.value)
        advanceUntilIdle()

        verify(controller).sendMessageBlocking(account, message)
        val reported = (event.value as AutocryptSetupTransferResult.Failure).exception
        assertEquals(failure.javaClass, reported.javaClass)
        assertEquals(failure.message, reported.message)
    }

    @Test
    fun slowerSuccessfulTransportFinishesWithoutASecondDisplayDelay() = runTest {
        val controller = mock<MessagingController>()
        val account = AccountIdFactory.create()
        val setup = AutocryptSetupMessage(mock(), mock())
        lateinit var pendingSend: Runnable
        val worker = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                pendingSend = block
            }
        }
        val event = AutocryptSetupTransferLiveEvent(controller, this, worker)

        event.sendMessageAsync(account, setup)
        runCurrent()
        advanceTimeBy(2500)
        runCurrent()
        assertNull(event.value)
        pendingSend.run()
        runCurrent()

        verify(controller).sendMessageBlocking(account, setup.setupMessage)
        assertEquals(AutocryptSetupTransferResult.Success(setup.showTransferCodePi), event.value)
    }

    @Test
    fun cancellationDuringTheMinimumDisplayIntervalPublishesNoResult() = runTest {
        val controller = mock<MessagingController>()
        val account = AccountIdFactory.create()
        val setup = AutocryptSetupMessage(mock(), mock())
        val owner = Job()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val event = AutocryptSetupTransferLiveEvent(controller, CoroutineScope(owner + dispatcher), dispatcher)

        event.sendMessageAsync(account, setup)
        runCurrent()
        verify(controller).sendMessageBlocking(account, setup.setupMessage)
        owner.cancel()
        advanceUntilIdle()

        assertNull(event.value)
    }
}
