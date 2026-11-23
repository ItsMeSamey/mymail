package app.smallthings.email.core.ui.contract.mvi

import app.cash.turbine.test
import androidx.lifecycle.ViewModelStore
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.runCurrent
import app.smallthings.email.core.testing.coroutines.MainDispatcherHelper

@OptIn(ExperimentalCoroutinesApi::class)
class BaseViewModelTest {

    @OptIn(ExperimentalCoroutinesApi::class)
    private val mainDispatcher = MainDispatcherHelper(UnconfinedTestDispatcher())

    @BeforeTest
    fun setUp() {
        mainDispatcher.setUp()
    }

    @AfterTest
    fun tearDown() {
        mainDispatcher.tearDown()
    }

    @Test
    fun `should emit initial state`() = runTest {
        val testSubject = TestBaseViewModel()

        assertThat(testSubject.state.value).isEqualTo("Initial state")
    }

    @Test
    fun `should update state`() = runTest {
        val testSubject = TestBaseViewModel()

        testSubject.event("Test event")

        assertThat(testSubject.state.value).isEqualTo("Test event")

        testSubject.event("Another test event")

        assertThat(testSubject.state.value).isEqualTo("Another test event")
    }

    @Test
    fun `should emit effects`() = runTest {
        val testSubject = TestBaseViewModel()

        testSubject.effect.test {
            testSubject.effect("Test effect")

            assertThat(awaitItem()).isEqualTo("Test effect")

            testSubject.effect("Another test effect")

            assertThat(awaitItem()).isEqualTo("Another test effect")
        }
    }

    @Test
    fun `handleOneTimeEvent() should execute block`() = runTest {
        val testSubject = TestBaseViewModel()
        var eventHandled = false

        testSubject.callHandleOneTimeEvent(event = "event") {
            eventHandled = true
        }

        assertThat(eventHandled).isTrue()
    }

    @Test
    fun `handleOneTimeEvent() should execute block only once`() = runTest {
        val testSubject = TestBaseViewModel()
        var eventHandledCount = 0

        repeat(2) {
            testSubject.callHandleOneTimeEvent(event = "event") {
                eventHandledCount++
            }
        }

        assertThat(eventHandledCount).isEqualTo(1)
    }

    @Test
    fun `handleOneTimeEvent() should support multiple one-time events`() = runTest {
        val testSubject = TestBaseViewModel()
        var eventOneHandled = false
        var eventTwoHandled = false

        testSubject.callHandleOneTimeEvent(event = "eventOne") {
            eventOneHandled = true
        }

        assertThat(eventOneHandled).isTrue()
        assertThat(eventTwoHandled).isFalse()

        testSubject.callHandleOneTimeEvent(event = "eventTwo") {
            eventTwoHandled = true
        }

        assertThat(eventOneHandled).isTrue()
        assertThat(eventTwoHandled).isTrue()
    }

    @Test
    fun `durable completion while stopped is delivered once to recreated observer`() = runTest {
        val testSubject = TestBaseViewModel(durableEffects = true)
        val delivered = mutableListOf<String>()
        val firstScreen = backgroundScope.launch {
            testSubject.collectEffects { delivered += it }
        }
        runCurrent()

        // STOP destroys the screen's STARTED collection, while its ViewModel is retained.
        firstScreen.cancelAndJoin()
        testSubject.effect("completed while stopped")
        runCurrent()
        assertThat(delivered).isEqualTo(emptyList())

        val recreatedScreen = backgroundScope.launch {
            testSubject.collectEffects { delivered += it }
        }
        runCurrent()
        assertThat(delivered).isEqualTo(listOf("completed while stopped"))

        // Another rotation/resume must not replay the acknowledged completion.
        recreatedScreen.cancelAndJoin()
        backgroundScope.launch { testSubject.collectEffects { delivered += it } }
        runCurrent()
        assertThat(delivered).isEqualTo(listOf("completed while stopped"))
    }

    @Test
    fun `navigation cancellation during handler still acknowledges completion`() = runTest {
        val testSubject = TestBaseViewModel(durableEffects = true)
        val delivered = mutableListOf<String>()
        lateinit var screen: Job
        screen = backgroundScope.launch {
            testSubject.collectEffects {
                delivered += it
                // A navigation callback may synchronously detach its own view.
                screen.cancel()
            }
        }
        runCurrent()
        testSubject.effect("navigate")
        runCurrent()

        backgroundScope.launch { testSubject.collectEffects { delivered += it } }
        runCurrent()
        assertThat(delivered).isEqualTo(listOf("navigate"))
    }

    @Test
    fun `unsuccessful handler leaves effect available for a new active observer`() = runTest {
        val testSubject = TestBaseViewModel(durableEffects = true)
        val delivered = mutableListOf<String>()
        testSubject.effect("completion")
        backgroundScope.launch {
            try {
                testSubject.collectEffects { error("screen could not handle effect") }
            } catch (_: IllegalStateException) {
                // The failed destination was not committed and must not acknowledge.
            }
        }
        runCurrent()

        backgroundScope.launch { testSubject.collectEffects { delivered += it } }
        runCurrent()
        assertThat(delivered).isEqualTo(listOf("completion"))
    }

    @Test
    fun `overlapping screen observers cannot deliver one completion twice`() = runTest {
        val testSubject = TestBaseViewModel(durableEffects = true)
        val delivered = mutableListOf<String>()
        repeat(2) {
            backgroundScope.launch { testSubject.collectEffects { delivered += it } }
        }
        runCurrent()
        testSubject.effect("completion")
        runCurrent()

        assertThat(delivered).isEqualTo(listOf("completion"))
    }

    @Test
    fun `pending effects preserve order and do not leak to a replacement account viewmodel`() = runTest {
        val testSubject = TestBaseViewModel(durableEffects = true)
        testSubject.effect("first")
        testSubject.effect("second")
        val replacementAccount = TestBaseViewModel(durableEffects = true)
        val replacementEffects = mutableListOf<String>()
        backgroundScope.launch { replacementAccount.collectEffects { replacementEffects += it } }
        runCurrent()
        assertThat(replacementEffects).isEqualTo(emptyList())

        val delivered = mutableListOf<String>()
        backgroundScope.launch { testSubject.collectEffects { delivered += it } }
        runCurrent()
        assertThat(delivered).isEqualTo(listOf("first", "second"))
    }

    @Test
    fun `clearing a popped route discards pending and late effects`() = runTest {
        val testSubject = TestBaseViewModel(durableEffects = true)
        val store = ViewModelStore()
        store.put("route", testSubject)
        testSubject.effect("completion before pop")

        store.clear()
        testSubject.effect("late completion after pop")
        val delivered = mutableListOf<String>()
        val staleObserver = backgroundScope.launch {
            testSubject.collectEffects { delivered += it }
        }
        runCurrent()

        assertThat(delivered).isEqualTo(emptyList())
        assertThat(staleObserver.isCompleted).isTrue()
    }

    private class TestBaseViewModel(
        durableEffects: Boolean = false,
    ) : BaseViewModel<String, String, String>("Initial state", durableEffects = durableEffects) {
        override fun event(event: String) {
            updateState { event }
        }

        fun callHandleOneTimeEvent(event: String, block: () -> Unit) {
            handleOneTimeEvent(event, block)
        }

        fun effect(effect: String) {
            emitEffect(effect)
        }
    }
}
