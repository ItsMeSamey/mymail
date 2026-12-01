package app.smallthings.email.feature.account.settings.impl.ui

import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import assertk.assertThat
import assertk.assertions.isEqualTo
import kotlin.test.Test
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import app.smallthings.email.core.ui.contract.mvi.BaseViewModel
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
internal class NativeAccountSettingsLifecycleTest {
    @Test
    fun `background completion survives recreated view and is acknowledged once`() {
        // The navigation entry retains this ViewModel while its Activity/View is recreated.
        val model = CompletionModel()
        var delivered = 0
        fun mount(activity: ComponentActivity) {
            activity.setContentView(nativeAccountSettingsHost(
                context = activity,
                lifecycleOwner = activity,
                viewModel = model,
                onEffect = { delivered++ },
            ) { _, _, _ -> View(activity) })
            shadowOf(Looper.getMainLooper()).idle()
        }

        val first = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        mount(first.get())
        first.pause().stop()
        shadowOf(Looper.getMainLooper()).idle()
        model.complete()
        shadowOf(Looper.getMainLooper()).idle()
        assertThat(delivered).isEqualTo(0)
        first.destroy()

        val replacement = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        mount(replacement.get())
        assertThat(delivered).isEqualTo(1)
        replacement.pause().stop().destroy()

        // A later view of the same retained entry must not repeat already handled navigation.
        val resumed = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        mount(resumed.get())
        assertThat(delivered).isEqualTo(1)
        resumed.pause().stop().destroy()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `immediate terminal detach cancels collector while its owner remains started`() {
        // Force Main.immediate-style eager launch so detach happens before start() returns.
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val activity = controller.get()
            val container = FrameLayout(activity)
            activity.setContentView(container)
            shadowOf(Looper.getMainLooper()).idle()
            assertThat(container.isAttachedToWindow).isEqualTo(true)
            val model = CompletionModel()
            model.complete()
            var delivered = 0
            lateinit var host: View
            host = nativeAccountSettingsHost(
                context = activity,
                lifecycleOwner = activity,
                viewModel = model,
                onEffect = {
                    delivered++
                    container.removeView(host)
                },
            ) { _, _, _ -> View(activity) }
            container.addView(host)
            assertThat(delivered).isEqualTo(1)
            assertThat(host.parent).isEqualTo(null)
            assertThat(activity.lifecycle.currentState.isAtLeast(
                androidx.lifecycle.Lifecycle.State.STARTED,
            )).isEqualTo(true)

            // Detaching the host must cancel the already published job. This event must queue,
            // not be delivered to the detached host through an orphaned eager coroutine.
            model.complete()
            assertThat(delivered).isEqualTo(1)
            val replacement = nativeAccountSettingsHost(
                context = activity,
                lifecycleOwner = activity,
                viewModel = model,
                onEffect = { delivered++ },
            ) { _, _, _ -> View(activity) }
            container.addView(replacement)
            assertThat(delivered).isEqualTo(2)
        } finally {
            controller.pause().stop().destroy()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `rebinding keeps root attached and updates callbacks to the latest state`() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val activity = controller.get()
            val model = StateModel()
            var attaches = 0
            var detaches = 0
            var clickedState = -1
            val host = nativeAccountSettingsHost(
                context = activity,
                lifecycleOwner = activity,
                viewModel = model,
                onEffect = {},
            ) { state, _, existingView ->
                (existingView ?: View(activity).apply {
                    addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                        override fun onViewAttachedToWindow(view: View) { attaches++ }
                        override fun onViewDetachedFromWindow(view: View) { detaches++ }
                    })
                }).apply {
                    tag = state
                    setOnClickListener { clickedState = state }
                }
            } as FrameLayout
            activity.setContentView(host)
            shadowOf(Looper.getMainLooper()).idle()
            val original = host.getChildAt(0)
            assertThat(attaches).isEqualTo(1)

            model.change(1)
            shadowOf(Looper.getMainLooper()).idle()
            assertThat(host.getChildAt(0) === original).isEqualTo(true)
            assertThat(attaches).isEqualTo(1)
            assertThat(detaches).isEqualTo(0)
            original.performClick()
            assertThat(clickedState).isEqualTo(1)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private class StateModel : BaseViewModel<Int, Unit, Unit>(initialState = 0) {
        override fun event(event: Unit) = Unit
        fun change(value: Int) { updateState { value } }
    }

    private class CompletionModel : BaseViewModel<Unit, Unit, Completion>(
        initialState = Unit,
        durableEffects = true,
    ) {
        override fun event(event: Unit) = Unit
        fun complete() { emitEffect(Completion.Done) }
    }

    private enum class Completion { Done }
}
