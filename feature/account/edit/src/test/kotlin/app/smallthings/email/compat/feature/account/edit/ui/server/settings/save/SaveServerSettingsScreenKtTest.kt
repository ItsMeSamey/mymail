package app.smallthings.email.compat.feature.account.edit.ui.server.settings.save

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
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
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.components.NativeCenteredTopBarLayout

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class SaveServerSettingsScreenKtTest {
    @Test
    fun `saving cannot navigate back until a failure allows recovery`() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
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
        shadowOf(Looper.getMainLooper()).idle()
        val toolbar = descendants(screen).filterIsInstance<NativeCenteredTopBarLayout>().single()
        toolbar.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        assertThat(toolbar.titleView.measuredWidth > 0).isTrue()
        val back = descendants(screen).filterIsInstance<NativeMaterialButtonView>().single()
        assertThat(back.isEnabled).isFalse()

        viewModel.state.value = State(isLoading = false, error = Failure.SaveServerSettingsFailed("test"))
        shadowOf(Looper.getMainLooper()).idle()
        assertThat(back.isEnabled).isTrue()
        back.performClick()
        assertThat(viewModel.events).contains(Event.OnBackClicked)
        controller.pause().stop().destroy()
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
