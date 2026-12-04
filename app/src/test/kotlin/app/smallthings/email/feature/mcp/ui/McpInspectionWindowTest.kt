package app.smallthings.email.feature.mcp.ui

import android.app.Application
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import androidx.activity.ComponentActivity
import app.smallthings.email.android.R
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import java.time.Duration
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class, qualifiers = "w320dp-h640dp")
class McpInspectionWindowTest {
    @get:Rule val visible = RobolectricVisibleWindowRule()

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }

    private fun assertReadable(label: TextView) {
        val panel = generateSequence(label.parent as? View) { it.parent as? View }
            .filterIsInstance<org.smallthingz.ui.NativeBoundedDialog>().single()
        val fill = (panel.background as android.graphics.drawable.GradientDrawable).color!!.defaultColor
        assertTrue(androidx.core.graphics.ColorUtils.calculateContrast(label.currentTextColor, fill) >= 4.5)
    }

    private fun focus(decor: View) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        val root = requireNotNull(View::class.java.getMethod("getViewRootImpl").invoke(decor)) {
            "Dialog did not attach its decor (attached=${decor.isAttachedToWindow}, shown=${decor.isShown}, size=${decor.width}x${decor.height})"
        }
        Shadow.extract<ShadowViewRootImpl>(root).callWindowFocusChanged(true)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
    }

    @Test fun oneLiveWindowOwnsTheTitleAndBodyCursorAndRetiresOnDismiss() {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
            val activity = controller.get()
            activity.setTheme(R.style.Theme_Email_Light)
            activity.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
            shadowOf(activity.getSystemService(AccessibilityManager::class.java)).setEnabled(true)
            val anchor = View(activity)
            activity.setContentView(anchor)
            var dismissed = 0
            var pressed = 0
            McpNativeSheet(anchor, "Review", { dismissed++ }).use { sheet ->
                val first = sheet.paragraph(sheet.body).apply { setPlainText("Correo de prueba") }
                val second = sheet.paragraph(sheet.body).apply { setPlainText("البريد 123") }
                val deny = sheet.button(sheet.actions, "Deny") { pressed++ }
                sheet.button(sheet.actions, "Allow", filled = true) { pressed++ }
                sheet.show()
                val window = requireNotNull(sheet.dialog.window)
                assertTrue(window.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_SECURE != 0)
                assertEquals(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_UNSPECIFIED,
                    window.attributes.softInputMode and android.view.WindowManager.LayoutParams.SOFT_INPUT_MASK_STATE)
                val decor = window.decorView
                focus(decor)
                val heading = descendants(decor).filterIsInstance<TextView>().single { it.isAccessibilityHeading }
                assertReadable(first)
                val selection = Bundle().apply {
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 2)
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, 2)
                }
                assertTrue(first.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selection))
                assertEquals(2, second.createAccessibilityNodeInfo().textSelectionEnd)
                assertEquals(2, heading.createAccessibilityNodeInfo().textSelectionEnd)
                assertEquals(2, requireNotNull(deny.view.createAccessibilityNodeInfo()).textSelectionEnd)
                val word = Bundle().apply {
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_MOVEMENT_GRANULARITY_INT, AccessibilityNodeInfo.MOVEMENT_GRANULARITY_WORD)
                }
                assertTrue(second.performAccessibilityAction(AccessibilityNodeInfo.ACTION_NEXT_AT_MOVEMENT_GRANULARITY, word))
                assertEquals(6, first.createAccessibilityNodeInfo().textSelectionEnd)
                assertEquals(6, heading.createAccessibilityNodeInfo().textSelectionEnd)
                assertEquals(6, requireNotNull(deny.view.createAccessibilityNodeInfo()).textSelectionEnd)
                sheet.dialog.cancel()
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(350))
                assertFalse(sheet.dialog.isShowing)
                assertEquals(1, dismissed)
                assertEquals(0, pressed)
                assertFalse(first.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selection))
            }
        }
    }
    @Test fun busyWindowRejectsOutsideAndBackUntilItsOwnerReadmitsDismissal() {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
            val activity = controller.get()
            activity.setTheme(R.style.Theme_Email_Light)
            val anchor = View(activity)
            activity.setContentView(anchor)
            var busy = true
            var dismissed = 0
            var pressed = 0
            McpNativeSheet(anchor, "Review", { dismissed++ }).use { sheet ->
                sheet.button(sheet.actions, "Allow", filled = true) { pressed++ }
                sheet.setDismissalAdmission { !busy }
                sheet.show()
                focus(requireNotNull(sheet.dialog.window).decorView)
                sheet.dialog.cancel()
                @Suppress("DEPRECATION")
                sheet.dialog.onBackPressed()
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(350))
                assertTrue(sheet.dialog.isShowing)
                assertEquals(0, dismissed)
                assertEquals(0, pressed)
                busy = false
                sheet.refreshDismissalAdmission()
                sheet.dialog.cancel()
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(350))
                assertEquals(1, dismissed)
                assertEquals(0, pressed)
            }
        }
    }

    @Test
    @Config(qualifiers = "w320dp-h420dp")
    @Suppress("DEPRECATION")
    fun oversizedBodyIsClippedAndTheActionFooterCanStillActivate() {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
            val activity = controller.get()
            activity.setTheme(R.style.Theme_Email_Dark)
            val resources = activity.resources
            val original = android.content.res.Configuration(resources.configuration)
            resources.updateConfiguration(android.content.res.Configuration(original).apply { fontScale = 2f }, resources.displayMetrics)
            try {
                val anchor = View(activity)
                activity.setContentView(anchor)
                var actions = 0
                McpNativeSheet(anchor, "Review", {}).use { sheet ->
                    val labels = (1..30).map {
                        sheet.paragraph(sheet.body).apply { setPlainText("تفاصيل البريد $it") }
                    }
                    sheet.button(sheet.actions, "Decline this operation") { actions++ }
                    val confirm = sheet.button(sheet.actions, "Confirm this operation", filled = true) { actions++ }
                    sheet.show()
                    val window = requireNotNull(sheet.dialog.window).decorView
                    focus(window)
                    assertReadable(labels.first())
                    assertTrue(labels.first().textSize > 20f)
                    val clipped = labels.last().createAccessibilityNodeInfo()
                    val bounds = android.graphics.Rect()
                    clipped.getBoundsInScreen(bounds)
                    assertFalse(clipped.isVisibleToUser)
                    assertTrue(bounds.isEmpty)
                    val charRequest = Bundle().apply {
                    putInt(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_START_INDEX, 0)
                    putInt(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_LENGTH, 1)
                }
                val key = AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_KEY
                val visibleLabel = labels.first()
                val visibleNode = visibleLabel.createAccessibilityNodeInfo()
                val visibleBounds = android.graphics.Rect()
                visibleNode.getBoundsInScreen(visibleBounds)
                visibleLabel.addExtraDataToAccessibilityNodeInfo(visibleNode, key, charRequest)
                val glyph = visibleNode.extras.getParcelableArray(key)?.single() as? android.graphics.RectF
                assertNotNull("Visible UTF-16 character provides screen geometry", glyph)
                assertTrue(android.graphics.RectF(visibleBounds).contains(requireNotNull(glyph)))
                labels.last().addExtraDataToAccessibilityNodeInfo(clipped, key, charRequest)
                assertFalse(clipped.extras.containsKey(key))
                assertFalse(labels.last().performAccessibilityAction(AccessibilityNodeInfo.ACTION_NEXT_AT_MOVEMENT_GRANULARITY, Bundle()))
                    confirm.view.requestRectangleOnScreen(android.graphics.Rect(0, 0, confirm.view.width, confirm.view.height), true)
                    assertTrue(confirm.view.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
                    assertEquals(1, actions)
                }
            } finally {
                resources.updateConfiguration(original, resources.displayMetrics)
            }
        }
    }

}
