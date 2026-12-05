package app.smallthings.email.compat.feature.account.edit.ui.server.settings.save

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import app.smallthings.email.core.ui.theme.api.NativeToolbarBackAction
import app.smallthings.email.compat.feature.account.edit.ui.server.settings.save.SaveServerSettingsContract.Effect
import app.smallthings.email.compat.feature.account.edit.ui.server.settings.save.SaveServerSettingsContract.Event
import app.smallthings.email.compat.feature.account.edit.ui.server.settings.save.SaveServerSettingsContract.Failure
import app.smallthings.email.compat.feature.account.edit.ui.server.settings.save.SaveServerSettingsContract.State
import assertk.assertThat
import assertk.assertions.contains
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Test
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.smallthingz.ui.MaterialActionButton
import org.smallthingz.ui.NativeRichTextView

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class SaveServerSettingsScreenKtTest {
    @get:Rule
    val visibleWindow = RobolectricVisibleWindowRule()

    @Test
    fun `saving cannot navigate back until a failure allows recovery`() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val activity = controller.get()
        val viewModel = RecordingViewModel()
        val screen = SaveServerSettingsScreen(
            context = activity,
            lifecycleOwner = activity,
            title = "Incoming server",
            onNext = {},
            onBack = {},
            viewModel = viewModel,
        )
        activity.setContentView(screen)
        assertThat(screen.isAttachedToWindow).isTrue()
        val title = descendants(screen).filterIsInstance<NativeRichTextView>().single { it.isAccessibilityHeading }
        val toolbar = title.parent as android.view.ViewGroup
        toolbar.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        assertThat(title.measuredWidth > 0).isTrue()
        val back = descendants(screen).filterIsInstance<MaterialActionButton>().single()
        val up = descendants(toolbar).filterIsInstance<NativeToolbarBackAction>().single()
        dispatchUntil { Event.SaveServerSettings in viewModel.events }
        assertThat(back.isEnabled).isFalse()
        assertThat(up.isEnabled).isFalse()
        back.performClick()
        up.performClick()
        assertThat(Event.OnBackClicked in viewModel.events).isFalse()

        viewModel.state.value = State(isLoading = false, error = Failure.SaveServerSettingsFailed("test"))
        dispatchUntil { back.isEnabled && up.isEnabled }
        assertThat(back.isEnabled).isTrue()
        back.performClick()
        assertThat(viewModel.events).contains(Event.OnBackClicked)
        viewModel.events.clear()
        up.performClick()
        assertThat(viewModel.events).contains(Event.OnBackClicked)
        controller.pause().stop().destroy()
    }

    private fun dispatchUntil(condition: () -> Boolean) {
        // Native status animation can keep scheduling frames. Wait only for the observed binding.
        repeat(32) {
            if (condition()) return
            shadowOf(Looper.getMainLooper()).runOneTask()
        }
        assertThat(condition()).isTrue()
    }

    private class RecordingViewModel : SaveServerSettingsContract.ViewModel {
        override val isIncoming = true
        override val state = MutableStateFlow(State())
        override val effect = MutableSharedFlow<Effect>()
        val events = mutableListOf<Event>()
        override fun event(event: Event) { events += event }
    }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
        }
    }
}
