package app.smallthings.email.legacy.ui.settings.account

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.text.SpannableString
import android.text.style.URLSpan
import android.widget.Button
import android.widget.TextView
import androidx.activity.ComponentActivity
import app.smallthings.email.android.R
import app.smallthings.email.core.android.testing.RobolectricFrameRule
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import app.smallthings.email.core.android.testing.advancePausedFrames
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowViewRootImpl
import org.smallthingz.ui.SettingsToggleRow

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class AccountCryptoPromptTest {
    @get:Rule val windows = RobolectricVisibleWindowRule()
    @get:Rule val frames = RobolectricFrameRule()

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }

    private fun focus(view: View) {
        val main = shadowOf(Looper.getMainLooper())
        repeat(64) { if (!view.isAttachedToWindow) main.idleFor(java.time.Duration.ofMillis(16)) }
        assertTrue("Window is attached", view.isAttachedToWindow)
        val impl = View::class.java.getMethod("getViewRootImpl").invoke(view)
        val shadow = Shadow.extract<ShadowViewRootImpl>(impl)
        shadow.callDispatchResized()
        view.measure(View.MeasureSpec.makeMeasureSpec(560, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.AT_MOST))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        shadow.callWindowFocusChanged(true)
        advancePausedFrames(240)
    }

    @Test fun cryptoPromptPreservesLinkSpansAndEmitsOnlyExplicitPreferenceDecision() {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            val activity = host.get().apply { setTheme(R.style.Theme_Email_Light) }
            val decisions = mutableListOf<String>()
            var draft = false
            var persisted = false
            fun show(): AccountCryptoPrompt {
                val prompt = AccountCryptoPrompt(activity, "Encryption", Runnable { decisions += "dismiss" })
                val description = SpannableString("Learn more").apply {
                    setSpan(URLSpan("https://example.invalid/encryption"), 0, length, 0)
                }
                prompt.addMessage(description, true)
                prompt.addToggle("Prefer encryption", persisted) { draft = it }
                prompt.addAction("Cancel", false) { decisions += "cancel" }
                prompt.addAction("Apply", true) { persisted = draft; decisions += "apply" }
                prompt.build().show()
                val decor = requireNotNull(prompt.dialog.window).decorView
                focus(decor)
                val link = descendants(decor).filterIsInstance<TextView>().single { it.text.toString() == "Learn more" }
                assertEquals(1, link.urls.size)
                assertNotNull(link.movementMethod)
                descendants(decor).filterIsInstance<SettingsToggleRow>().single().performClick()
                return prompt
            }
            fun click(prompt: AccountCryptoPrompt, label: String) {
                descendants(requireNotNull(prompt.dialog.window).decorView).filterIsInstance<Button>()
                    .single { it.text == label }.performClick()
                advancePausedFrames(360)
                prompt.close()
            }
            val first = show()
            assertTrue(draft)
            click(first, "Cancel")
            assertFalse(persisted)
            draft = false
            val second = show()
            click(second, "Apply")
            assertTrue(persisted)
            assertEquals(listOf("cancel", "apply"), decisions)
        }
    }
    @Test fun providerPickerHasNoFooterAndOnlyDispatchesTheChosenProvider() {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            val activity = host.get()
            val chosen = mutableListOf<String>()
            val prompt = AccountCryptoPrompt(activity, "Provider", Runnable { chosen += "dismiss" })
            prompt.addChoice("System provider", null, true) { chosen += "system" }
            prompt.addChoice("Other provider", null, false) { chosen += "other" }
            prompt.build().show()
            val decor = requireNotNull(prompt.dialog.window).decorView
            focus(decor)
            val views = descendants(decor).toList()
            assertTrue(views.filterIsInstance<Button>().isEmpty())
            val rows = views.filterIsInstance<org.smallthingz.ui.SettingsActionRow>()
            assertEquals(2, rows.size)
            assertTrue(rows.first().createAccessibilityNodeInfo().isChecked)
            assertTrue(rows.last().performClick())
            assertEquals(listOf("other"), chosen)
            prompt.close()
            prompt.dialog.dismiss()
            rows.first().performClick()
            assertEquals(listOf("other"), chosen)
        }
    }
}
