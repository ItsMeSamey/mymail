package app.smallthings.email.compat.feature.settings.import.ui

import android.app.Application
import android.os.Bundle
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.FragmentContainerView
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SettingsImportHostLifecycleTest {
    @Test
    fun `retained import host restores its fragment and result listener after reattachment`() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val parent = FrameLayout(activity)
            activity.setContentView(parent)
            val root = FrameLayout(activity)
            val host = FragmentContainerView(activity).apply { id = View.generateViewId() }
            root.addView(host)
            val results = mutableListOf<String>()
            root.bindImportFragmentHost(
                activity, host, SettingsImportAction.Overview,
                onImportSuccess = { results += "success" },
                onBack = { results += "back" },
                fragmentClass = ReattachImportFragment::class.java,
            )
            parent.addView(root)
            shadowOf(Looper.getMainLooper()).idle()
            val manager = activity.supportFragmentManager
            val original = manager.findFragmentById(host.id)
            assertThat(original).isNotNull()
            manager.setFragmentResult(SettingsImportFragment.FRAGMENT_RESULT_KEY,
                Bundle().apply { putBoolean(SettingsImportFragment.FRAGMENT_RESULT_ACCOUNT_IMPORTED, true) })

            // Reattach before the queued fragment removal executes, matching a retained native route.
            parent.removeView(root)
            parent.addView(root)
            shadowOf(Looper.getMainLooper()).idle()
            val replacement = manager.findFragmentById(host.id)
            assertThat(replacement).isNotNull()
            assertThat(replacement === original).isFalse()
            manager.setFragmentResult(SettingsImportFragment.FRAGMENT_RESULT_KEY,
                Bundle().apply { putBoolean(SettingsImportFragment.FRAGMENT_RESULT_ACCOUNT_IMPORTED, false) })
            assertThat(results).isEqualTo(listOf("success", "back"))
        } finally {
            controller.pause().stop().destroy()
        }
    }
}

class ReattachImportFragment : Fragment() {
    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        View(requireContext())
}
