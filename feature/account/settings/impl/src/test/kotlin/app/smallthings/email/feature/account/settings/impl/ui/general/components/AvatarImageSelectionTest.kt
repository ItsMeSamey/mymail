package app.smallthings.email.feature.account.settings.impl.ui.general.components

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import assertk.assertThat
import assertk.assertions.isEqualTo
import kotlin.test.Test
import smallthingz.ui.components.NativeMaterialButtonView
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
internal class AvatarImageSelectionTest {
    @Test
    fun `rebinding retains focused image action and invokes its latest callback`() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val activity = controller.get()
            var selected = 0
            val view = AvatarImageSelection(activity) { selected = 1 }
            activity.setContentView(view)
            shadowOf(Looper.getMainLooper()).idle()
            val button = requireNotNull(findButton(view))
            button.isFocusableInTouchMode = true
            assertThat(button.requestFocus()).isEqualTo(true)

            assertThat(bindAvatarImageSelection(view, activity) { selected = 2 }).isEqualTo(true)
            assertThat(findButton(view) === button).isEqualTo(true)
            assertThat(button.hasFocus()).isEqualTo(true)
            button.performClick()
            assertThat(selected).isEqualTo(2)
            (view as AutoCloseable).close()

            // A different custom view must take the provider's replacement path.
            assertThat(bindAvatarImageSelection(View(activity), activity) {}).isEqualTo(false)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private fun findButton(root: View): NativeMaterialButtonView? {
        if (root is NativeMaterialButtonView) return root
        if (root is ViewGroup) {
            for (index in 0 until root.childCount) {
                findButton(root.getChildAt(index))?.let { return it }
            }
        }
        return null
    }
}
