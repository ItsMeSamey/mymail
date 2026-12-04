package app.smallthings.email.legacy.activity

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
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
