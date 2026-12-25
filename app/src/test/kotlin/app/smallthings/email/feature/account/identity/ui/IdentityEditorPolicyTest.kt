package app.smallthings.email.legacy.activity

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.core.ui.nativeui.mailParagraphColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.smallthingz.ui.SettingsToggleRow

class IdentityEditorPolicyTest : RobolectricTest() {
    private val policy = IdentityEditorPolicy

    @Test
    fun bundleWinsWithoutChangingNewIdentityTitleAndExistingWritesRequireFreshness() {
        assertEquals(policy.TITLE_CREATE, policy.entry(create = true, restored = false))
        assertEquals(policy.ARGUMENT, policy.entry(create = false, restored = false))
        assertEquals(policy.TITLE_CREATE or policy.RESTORED, policy.entry(create = true, restored = true))
        assertEquals(policy.RESTORED, policy.entry(create = false, restored = true))

        assertEquals(policy.APPEND, policy.write(create = true, sameLatest = false))
        assertEquals(0, policy.write(create = false, sameLatest = false))
        assertEquals(policy.REPLACE, policy.write(create = false, sameLatest = true))
        assertEquals(0, policy.settle(accountGone = false, applied = false))
        assertEquals(policy.FINISH, policy.settle(accountGone = true, applied = false))
    }

    @Test
    fun textErrorsAreOnlyPublishedOnBlurAndNeverEnableSave() {
        assertEquals(0, policy.validation(false, true, false, false, false, true))
        assertEquals(policy.PRIMARY_REQUIRED, policy.validation(false, true, false, false, true, true))
        assertEquals(0, policy.validation(false, true, true, false, true, true))
        assertEquals(policy.REPLY_INVALID, policy.validation(true, false, false, false, true, false))
        assertEquals(0, policy.validation(true, false, false, true, true, false))
        assertEquals(policy.SAVE_ENABLED, policy.validation(true, true, false, false, true, false))
    }

    @Test
    fun unopenedSignatureUsesTheOriginalNullableValueEvenWithHtmlFormatSelected() {
        assertEquals(policy.KEEP_SIGNATURE, policy.signature(false, true, false))
        assertEquals(policy.SHOW_SIGNATURE or policy.SHOW_PREVIEW or policy.LOAD_SIGNATURE or policy.KEEP_SIGNATURE,
            policy.signature(true, true, false))
        assertEquals(policy.SHOW_SIGNATURE or policy.SHOW_PREVIEW, policy.signature(true, true, true))
        assertEquals(0, policy.signature(false, true, true))
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class NativeIdentityToggleTest {
    @Test
    fun rebindPreservesEditorFocusAndTheSwitchOwnsBothLabelsAndItsAction() {
        val owner = Robolectric.buildActivity(Activity::class.java).setup().visible()
        val activity = owner.get()
        val detailId = View.generateViewId()
        val toggle = NativeIdentityToggle(activity, android.R.string.ok, android.R.string.cancel, detailId)
        val editor = EditText(activity)
        activity.setContentView(LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(editor)
            addView(toggle)
        })
        val row = toggle.getChildAt(0) as SettingsToggleRow
        val title = row.getChildAt(0) as TextView
        val detail = toggle.findViewById<TextView>(detailId)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(row.isAttachedToWindow)
        assertTrue(editor.requestFocus())
        assertTrue(editor.isFocused)
        val changes = mutableListOf<Boolean>()
        toggle.setOnCheckedChangeListener { _, checked -> changes += checked }
        val colors = activity.mailParagraphColors()
        toggle.rebind(false, colors)
        assertTrue(editor.isFocused)
        assertEquals(colors.onSurface, title.currentTextColor)
        assertEquals(colors.onSurfaceVariant, detail.currentTextColor)
        assertFalse(title.isFocusable)
        assertFalse(detail.isFocusable)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, detail.importantForAccessibility)
        val node = row.createAccessibilityNodeInfo()
        assertEquals("android.widget.Switch", node.className.toString())
        assertTrue(node.isCheckable)
        assertFalse(node.isChecked)
        assertEquals("${title.text}, ${detail.text}", node.text.toString())
        assertTrue(row.performClick())
        assertTrue(toggle.isChecked)
        assertTrue(row.createAccessibilityNodeInfo().isChecked)
        toggle.rebind(false, colors)
        assertSame(detail, toggle.findViewById<TextView>(detailId))
        assertEquals(listOf(true), changes)
        toggle.close()
        assertFalse(row.performClick())
        assertEquals(listOf(true), changes)
    }
}
