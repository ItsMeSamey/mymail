package app.smallthings.email.compat.feature.settings.import.ui

import android.app.Activity
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import app.smallthings.email.android.R
import app.smallthings.email.core.android.testing.RobolectricFrameRule
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowViewRootImpl
import org.smallthingz.ui.MaterialActionButton

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class PasswordPromptWindowTest {
    @get:Rule val visible = RobolectricVisibleWindowRule()
    @get:Rule val frames = RobolectricFrameRule()

    class Receiver : Fragment() {
        internal val results = mutableListOf<PasswordPromptResult>()
        @Deprecated("Legacy target-fragment callback")
        override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
            assertEquals(42, requestCode)
            assertEquals(Activity.RESULT_OK, resultCode)
            results += PasswordPromptResult.fromIntent(requireNotNull(data))
        }
    }

    @Test fun onlyExplicitConfirmationReturnsTheSelectedPasswords() {
        Robolectric.buildActivity(FragmentActivity::class.java).use { controller ->
            frames.focusEmptyWindow { controller.setup().visible().windowFocusChanged(true) }
            val activity = controller.get()
            activity.setTheme(R.style.Theme_Email_Light)
            val manager = activity.supportFragmentManager
            val receiver = Receiver()
            manager.beginTransaction().add(receiver, "import-owner").commitNow()
            fun prompt(): View {
                val dialog = PasswordPromptDialogFragment.create("example", "Fixture", true, "in.invalid",
                    true, "out.invalid", receiver, 42)
                dialog.showNow(manager, "passwords")
                val decor = requireNotNull(dialog.requireDialog().window).decorView
                frames.advance(32)
                val root = View::class.java.getMethod("getViewRootImpl").invoke(decor)
                Shadow.extract<ShadowViewRootImpl>(root).callWindowFocusChanged(true)
                frames.advance(32)
                return decor
            }
            fun View.button(label: Int) = descendants(this).filterIsInstance<MaterialActionButton>()
                .single { it.label == activity.getString(label) }
            val cancelled = prompt()
            cancelled.findViewById<EditText>(R.id.settings_import_incoming_server_password).setText("discard")
            cancelled.button(R.string.cancel_action).performClick()
            frames.advance(400)
            assertTrue(receiver.results.isEmpty())
            val confirmed = prompt()
            confirmed.findViewById<EditText>(R.id.settings_import_incoming_server_password).setText("fixture-incoming")
            confirmed.button(R.string.okay_action).performClick()
            frames.advance(64)
            assertEquals(listOf(PasswordPromptResult("example", "fixture-incoming", "fixture-incoming")), receiver.results)
        }
    }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }
}
