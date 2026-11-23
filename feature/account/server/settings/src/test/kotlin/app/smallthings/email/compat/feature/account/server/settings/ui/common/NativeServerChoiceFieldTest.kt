package app.smallthings.email.compat.feature.account.server.settings.ui.common

import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.fragment.app.FragmentActivity
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isTrue
import kotlin.test.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import smallthingz.ui.components.NativeSegmentedChoice

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class NativeServerChoiceFieldTest {
    private enum class ServerChoice { FIRST, SECOND }

    @Test
    fun `same display labels and reordered options retain typed callback identity without bind events`() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val activity = controller.get()
        // ActivityController drains the paused looper. Focus the empty window before
        // native animation owners attach, while retaining the real window input gate.
        controller.windowFocusChanged(true)
        val requests = mutableListOf<ServerChoice>()
        var options = listOf(ServerChoice.FIRST, ServerChoice.SECOND)
        var selected = ServerChoice.FIRST
        var translatedLabel = "Same label"
        lateinit var field: NativeServerChoiceField<ServerChoice>
        field = NativeServerChoiceField(
            activity, activity, "Protocol", { options }, { selected }, { translatedLabel },
        ) {
            requests += it
            selected = it
            field.bind()
        }
        try {
            activity.setContentView(field)
            layout(field)
            assertInteractive(field)
            val choices = field.choices()
            choices.getChildAt(1).performClick()
            assertThat(requests).isEqualTo(listOf(ServerChoice.SECOND))

            // Both translated labels still collide. Reordering must follow the values, not their positions.
            options = listOf(ServerChoice.SECOND, ServerChoice.FIRST)
            translatedLabel = "Identical translated label"
            field.bind()
            field.bind(enabled = false)
            field.bind(enabled = true)
            layout(field)
            assertThat(requests).isEqualTo(listOf(ServerChoice.SECOND))
            choices.getChildAt(1).performClick()
            assertThat(requests).isEqualTo(listOf(ServerChoice.SECOND, ServerChoice.FIRST))
        } finally {
            field.close()
            activity.setContentView(FrameLayout(activity))
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun `detached choices reject callbacks and retained field works after reattach until closed`() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val activity = controller.get()
        // ActivityController drains the paused looper. Focus the empty window before
        // native animation owners attach, while retaining the real window input gate.
        controller.windowFocusChanged(true)
        val requests = mutableListOf<ServerChoice>()
        val host = FrameLayout(activity)
        val field = NativeServerChoiceField(
            activity, activity, "Protocol",
            { listOf(ServerChoice.FIRST, ServerChoice.SECOND) },
            { ServerChoice.FIRST }, { "Same label" }, { requests += it },
        )
        try {
            host.addView(field)
            activity.setContentView(host)
            layout(host)
            assertInteractive(field)
            val second = field.choices().getChildAt(1)

            host.removeView(field)
            second.performClick()
            assertThat(requests).isEqualTo(emptyList<ServerChoice>())

            host.addView(field)
            layout(host)
            assertInteractive(field)
            second.performClick()
            assertThat(requests).isEqualTo(listOf(ServerChoice.SECOND))

            field.close()
            second.performClick()
            assertThat(requests).isEqualTo(listOf(ServerChoice.SECOND))
        } finally {
            field.close()
            activity.setContentView(FrameLayout(activity))
            controller.pause().stop().destroy()
        }
    }

    private fun assertInteractive(view: View) {
        assertThat(view.isAttachedToWindow).isTrue()
        assertThat(view.isShown).isTrue()
        assertThat(view.hasWindowFocus()).isTrue()
        assertThat(view.choices().acceptsNativeInput).isTrue()
    }

    private fun View.choices(): NativeSegmentedChoice =
        descendants().filterIsInstance<NativeSegmentedChoice>().single()

    private fun View.descendants(): Sequence<View> = sequence {
        yield(this@descendants)
        if (this@descendants is ViewGroup) {
            for (index in 0 until childCount) yieldAll(getChildAt(index).descendants())
        }
    }

    private fun layout(view: View) {
        view.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.AT_MOST),
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
    }
}
