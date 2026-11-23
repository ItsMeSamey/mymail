package app.smallthings.email.compat.feature.account.setup.ui

import android.view.View
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import app.smallthings.email.core.ui.contract.mvi.BaseViewModel
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class NativeSetupAttachmentTest {
    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `synchronous queued navigation detaches before another effect or initialization`() = runTest {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val activity = controller.get()
        val container = FrameLayout(activity)
        activity.setContentView(container)
        val testSubject = View(activity)
        container.addView(testSubject)
        assertThat(testSubject.isAttachedToWindow).isTrue()
        val owner = StartedOwner()
        val model = TestViewModel()
        val delivered = mutableListOf<String>()
        var renderCount = 0
        var initializeCount = 0
        model.send("detach")
        model.send("second")

        testSubject.observeSetup(
            owner = owner,
            model = model,
            effect = {
                delivered += it
                if (it == "detach") container.removeView(testSubject)
            },
            render = { renderCount++ },
            initialize = { initializeCount++ },
        )
        runCurrent()

        // The screen disappears, but its owner deliberately remains STARTED.
        assertThat(owner.lifecycle.currentState).isEqualTo(Lifecycle.State.STARTED)
        assertThat(delivered).isEqualTo(listOf("detach"))
        assertThat(renderCount).isEqualTo(0)
        assertThat(initializeCount).isEqualTo(0)
        model.send("while detached")
        runCurrent()
        assertThat(delivered).isEqualTo(listOf("detach"))

        // Reattachment consumes the still-pending entries once, without leaking the old collector.
        container.addView(testSubject)
        runCurrent()
        assertThat(delivered).isEqualTo(listOf("detach", "second", "while detached"))
        assertThat(renderCount).isEqualTo(1)
        assertThat(initializeCount).isEqualTo(1)

        container.removeView(testSubject)
        owner.destroy()
        controller.pause().stop().destroy()
    }

    private class StartedOwner : LifecycleOwner {
        private val registry = LifecycleRegistry(this).apply {
            currentState = Lifecycle.State.STARTED
        }
        override val lifecycle: Lifecycle = registry

        fun destroy() {
            registry.currentState = Lifecycle.State.DESTROYED
        }
    }

    private class TestViewModel : BaseViewModel<Unit, Unit, String>(
        initialState = Unit,
        durableEffects = true,
    ) {
        override fun event(event: Unit) = Unit
        fun send(effect: String) = emitEffect(effect)
    }
}
