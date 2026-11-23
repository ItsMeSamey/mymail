package app.smallthings.email.compat.feature.account.setup.ui.autodiscovery

import android.view.View
import android.widget.FrameLayout
import androidx.fragment.app.FragmentActivity
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isTrue
import kotlin.test.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import smallthingz.ui.components.NativeMaterialButtonView

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class NativeDiscoveryRevealTest {
    @Test
    fun `exit revokes retained action immediately and reversal keeps the same control`() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val activity = controller.get()
        // Establish real window admission before native animation owners are attached.
        controller.windowFocusChanged(true)
        val ui = activity.reverbUiEnvironment()
        var clicks = 0
        lateinit var reveal: NativeDiscoveryReveal
        val button = NativeMaterialButtonView(activity, ui.appearance.buttons.filled,
            ui.textDensity, ui.fontResolver, onClick = { if (reveal.acceptsNativeInput) clicks++ }).apply {
            bind("Edit configuration", true, ui.colors.buttonPalette)
        }
        reveal = NativeDiscoveryReveal(activity, activity, true, button)
        try {
            activity.setContentView(reveal)
            reveal.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.AT_MOST))
            reveal.layout(0, 0, reveal.measuredWidth, reveal.measuredHeight)
            assertThat(reveal.acceptsNativeInput).isTrue()
            button.performClick()
            assertThat(clicks).isEqualTo(1)
            val retainedParent = button.parent

            reveal.visible(false)
            assertThat(reveal.importantForAccessibility).isEqualTo(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS)
            button.performClick()
            assertThat(clicks).isEqualTo(1)

            reveal.visible(true)
            assertThat(button.parent === retainedParent).isTrue()
            button.performClick()
            assertThat(clicks).isEqualTo(2)

            activity.setContentView(FrameLayout(activity))
            button.performClick()
            assertThat(clicks).isEqualTo(2)
            reveal.close()
            button.performClick()
            assertThat(clicks).isEqualTo(2)
        } finally {
            reveal.close()
            activity.setContentView(FrameLayout(activity))
            controller.pause().stop().destroy()
        }
    }
}
