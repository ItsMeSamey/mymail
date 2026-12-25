package app.smallthings.email.android

import android.content.res.Configuration
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.InputDevice
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.smallthings.email.legacy.activity.AdaptiveMailPanes
import java.util.concurrent.FutureTask
import kotlin.math.roundToInt
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Exercises Android's real input routing across the packaged Rust JNI rather than a host substitute. */
@RunWith(AndroidJUnit4::class)
class AdaptivePanesInputTest {
    @Test fun compactFeedAndReaderReceiveEdgeTapsAfterCancelledDrag() = onMain {
        val p = mount(largeDarkRtl = false)
        try {
            p.place(1280, 520)
            val divider = p.part(R.id.folder_rail_divider)
            val x = (divider.left + divider.right) / 2f
            val dragDown = SystemClock.uptimeMillis()
            p.touch(MotionEvent.ACTION_DOWN, x, dragDown)
            p.touch(MotionEvent.ACTION_CANCEL, x, dragDown)
            val remembered = requireNotNull(p.savedWidths()).copyOf()
            for ((reader, target) in listOf(false to R.id.message_list_container, true to R.id.message_view_container)) {
                p.showCompactReader = reader
                p.place(320, 640)
                val content = p.part(target)
                val seen = mutableListOf<Int>()
                content.setOnTouchListener { _, event -> seen += event.actionMasked; true }
                try {
                    assertEquals(0, content.left)
                    assertEquals(p.width, content.right)
                    for (edge in floatArrayOf(1f, p.width - 1f)) {
                        val down = SystemClock.uptimeMillis()
                        p.touch(MotionEvent.ACTION_DOWN, edge, down)
                        p.touch(MotionEvent.ACTION_UP, edge, down)
                    }
                    assertEquals(List(2) { listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP) }.flatten(), seen)
                } finally {
                    content.setOnTouchListener(null)
                }
            }
            p.place(1280, 520)
            assertArrayEquals(remembered, p.savedWidths(), 0f)
        } finally {
            p.release()
        }
    }

    @Test fun resizedDarkRtlLayoutSurvivesReinflationAtDoubleText() = onMain {
        val p = mount(largeDarkRtl = true)
        val widths = try {
            p.place(1800, 650)
            val folder = p.part(R.id.adaptive_folder_rail)
            val feed = p.part(R.id.message_list_container)
            val f = p.part(R.id.folder_rail_divider)
            val m = p.part(R.id.message_list_divider)
            assertEquals(p.width, folder.right)
            assertTrue(f.isFocusable && m.isFocusable)
            assertTrue(!f.contentDescription.isNullOrBlank() && !m.contentDescription.isNullOrBlank())
            assertNotEquals(f.contentDescription, m.contentDescription)

            val origFolder = folder.width
            val origFeed = feed.width
            assertTrue(f.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_LEFT)))
            f.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_LEFT))
            p.place(1800, 650)
            assertTrue(folder.width > origFolder)
            assertEquals(origFeed, feed.width)

            val movedFolder = folder.width
            val node = m.createAccessibilityNodeInfo()
            try {
                assertNotNull(node.actionList.find { it.id == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD })
            } finally {
                @Suppress("DEPRECATION")
                node.recycle()
            }
            assertTrue(m.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null))
            p.place(1800, 650)
            assertEquals(movedFolder, folder.width)
            assertTrue(feed.width > origFeed)
            requireNotNull(p.savedWidths()).copyOf()
        } finally {
            p.release()
        }
        val reopened = mount(largeDarkRtl = true)
        try {
            reopened.restoreWidths(widths)
            reopened.place(320, 640)
            reopened.place(1800, 650)
            assertArrayEquals(widths, reopened.savedWidths(), 0f)
            val density = reopened.resources.displayMetrics.density
            assertEquals((density * widths[0]).roundToInt(), reopened.part(R.id.adaptive_folder_rail).width)
            assertEquals((density * widths[1]).roundToInt(), reopened.part(R.id.message_list_container).width)
        } finally {
            reopened.release()
        }
    }

    private fun mount(largeDarkRtl: Boolean): AdaptiveMailPanes {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val override = Configuration(base.resources.configuration).apply {
            orientation = Configuration.ORIENTATION_PORTRAIT
            fontScale = if (largeDarkRtl) 2f else 1f
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                if (largeDarkRtl) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        }
        val context = ContextThemeWrapper(
            base.createConfigurationContext(override),
            if (largeDarkRtl) R.style.Theme_Email_Dark else R.style.Theme_Email_Light,
        )
        val root = LayoutInflater.from(context).inflate(R.layout.split_message_list, null)
        return requireNotNull(root.findViewById<AdaptiveMailPanes>(R.id.container)).apply {
            layoutDirection = if (largeDarkRtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        }
    }

    private fun AdaptiveMailPanes.part(id: Int): View = requireNotNull(findViewById<View>(id))

    private fun AdaptiveMailPanes.place(widthDp: Int, heightDp: Int) {
        val density = resources.displayMetrics.density
        val w = (widthDp * density).roundToInt()
        val h = (heightDp * density).roundToInt()
        measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY),
        )
        layout(0, 0, w, h)
    }

    private fun AdaptiveMailPanes.touch(action: Int, x: Float, downTime: Long) {
        val pointer = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER }
        val coords = MotionEvent.PointerCoords().apply {
            this.x = x
            y = height / 2f
            pressure = if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) 0f else 1f
            size = 1f
        }
        val event = MotionEvent.obtain(
            downTime, SystemClock.uptimeMillis(), action, 1, arrayOf(pointer), arrayOf(coords),
            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0,
        )
        try {
            assertTrue("unhandled motion ${event.actionMasked} at x=$x", dispatchTouchEvent(event))
        } finally {
            event.recycle()
        }
    }

    private fun onMain(block: () -> Unit) {
        val task = FutureTask { block() }
        InstrumentationRegistry.getInstrumentation().runOnMainSync(task)
        task.get()
    }
}
