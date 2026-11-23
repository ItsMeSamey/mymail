package app.smallthings.email.compat.feature.settings.import.ui

import android.app.Activity
import android.app.Application
import android.view.View
import android.widget.FrameLayout
import assertk.assertThat
import assertk.assertions.isEqualTo
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class AttachmentLifecycleTest {
    @Test
    fun `retained import host runs setup again after being detached and reattached`() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val container = FrameLayout(activity)
            activity.setContentView(container)
            val host = View(activity)
            val calls = mutableListOf<String>()
            host.observeAttachmentLifecycle(
                onAttached = { calls += "attached" },
                onDetached = { calls += "detached" },
            )
            container.addView(host)
            container.removeView(host)
            container.addView(host)
            assertThat(calls).isEqualTo(listOf("attached", "detached", "attached"))
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
