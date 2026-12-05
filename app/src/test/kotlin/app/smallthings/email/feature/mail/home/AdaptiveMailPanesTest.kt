package app.smallthings.email.legacy.activity

import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.appcompat.app.AppCompatActivity
import app.smallthings.email.android.R
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w1200dp-h600dp-land-mdpi")
class AdaptiveMailPanesTest {
    @Test
    fun independentlyDragBothDividersAndRestoreAfterReinflating() = withActivity { activity ->
        val panes = activity.mount()
        val folders = panes.part(R.id.adaptive_folder_rail)
        val feed = panes.part(R.id.message_list_container)
        val reader = panes.part(R.id.message_view_container)
        val folderDivider = panes.part(R.id.folder_rail_divider)
        val feedDivider = panes.part(R.id.message_list_divider)

        assertEquals(0, folders.left)
        assertEquals(folders.right, folderDivider.left)
        assertEquals(folderDivider.right, feed.left)
        assertEquals(feed.right, feedDivider.left)
        assertEquals(feedDivider.right, reader.left)
        assertEquals(1200, reader.right)

        val initialFolder = folders.width
        val initialFeed = feed.width
        // Touch can acquire the narrow separator just outside its painted bounds.
        panes.drag(folderDivider.left - 8, 35)
        assertEquals(initialFolder + 35, folders.width)
        assertEquals(initialFeed, feed.width)
        panes.drag(feedDivider.left + feedDivider.width / 2, 50)
        assertEquals(initialFolder + 35, folders.width)
        assertEquals(initialFeed + 50, feed.width)
        val widths = panes.savedWidths()
        panes.release()

        val reopened = activity.mount()
        try {
            reopened.restoreWidths(widths)
            reopened.place(1200, 600)
            assertEquals(initialFolder + 35, reopened.part(R.id.adaptive_folder_rail).width)
            assertEquals(initialFeed + 50, reopened.part(R.id.message_list_container).width)
        } finally {
            reopened.release()
        }
    }

    @Test
    fun bothRtlDividersSupportKeyboardAndAccessibilityResizing() = withActivity { activity ->
        val panes = activity.mount(rtl = true)
        try {
            val folders = panes.part(R.id.adaptive_folder_rail)
            val feed = panes.part(R.id.message_list_container)
            val reader = panes.part(R.id.message_view_container)
            assertEquals(0, reader.left)
            assertEquals(1200, folders.right)

            for ((dividerId, resized) in listOf(R.id.folder_rail_divider to folders, R.id.message_list_divider to feed)) {
                val divider = panes.part(dividerId)
                assertFalse(divider.contentDescription.isNullOrBlank())
                assertTrue(divider.isFocusable)
                assertTrue(divider.requestFocusFromTouch())
                val initial = resized.width
                assertTrue(divider.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_LEFT)))
                divider.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_LEFT))
                panes.place(1200, 600)
                assertTrue(resized.width > initial)
                val afterKey = resized.width
                val actions = divider.createAccessibilityNodeInfo().actionList.map { it.id }
                assertTrue(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD in actions)
                assertTrue(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD in actions)
                assertTrue(divider.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, null))
                panes.place(1200, 600)
                assertTrue(resized.width < afterKey)
                assertTrue(divider.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null))
                panes.place(1200, 600)
                assertEquals(afterKey, resized.width)
            }
        } finally {
            panes.release()
        }
    }

    @Test
    fun drawerlessSearchKeepsBothPanesButNoEmptyRailOrFolderResizeTarget() = withActivity { activity ->
        for (rtl in listOf(false, true)) {
            val panes = activity.mount(rtl = rtl)
            try {
                val rail = panes.part(R.id.adaptive_folder_rail)
                val folderDivider = panes.part(R.id.folder_rail_divider)
                val feed = panes.part(R.id.message_list_container)
                val feedDivider = panes.part(R.id.message_list_divider)
                val reader = panes.part(R.id.message_view_container)
                val rememberedRail = rail.width
                panes.folderRailEnabled = false
                panes.place(1200, 600)

                assertTrue(panes.isSplit)
                assertEquals(View.GONE, rail.visibility)
                assertEquals(View.GONE, folderDivider.visibility)
                assertFalse(folderDivider.requestFocusFromTouch())
                assertEquals(1200, feed.width + feedDivider.width + reader.width)
                if (rtl) assertEquals(1200, feed.right) else assertEquals(0, feed.left)
                val oldFeed = feed.width
                assertTrue(feedDivider.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null))
                panes.place(1200, 600)
                assertTrue(feed.width > oldFeed)

                panes.folderRailEnabled = true
                panes.place(1200, 600)
                assertEquals(rememberedRail, rail.visibleWidth)
                assertTrue(folderDivider.isShown)
            } finally {
                panes.release()
            }
        }
    }

    @Test
    @Config(qualifiers = "w360dp-h720dp-port-mdpi")
    fun compactFeedAndReaderUseWholeViewportAndRetainWidePreferences() = withActivity { activity ->
        val panes = activity.mount()
        try {
            panes.restoreWidths(floatArrayOf(90f, 350f))
            panes.place(1200, 600)
            val original = panes.savedWidths()
            val feed = panes.part(R.id.message_list_container)
            val reader = panes.part(R.id.message_view_container)
            for (isReader in listOf(false, true)) {
                panes.showCompactReader = isReader
                // An open IME can leave a portrait body shorter than its width.
                panes.place(360, 280)
                assertEquals(if (isReader) 0 else 360, feed.visibleWidth)
                assertEquals(if (isReader) 360 else 0, reader.visibleWidth)
                assertEquals(0, panes.part(R.id.adaptive_folder_rail).visibleWidth)
                for (id in listOf(R.id.folder_rail_divider, R.id.message_list_divider)) {
                    val divider = panes.part(id)
                    assertEquals(0, divider.visibleWidth)
                    assertFalse(divider.isShown && divider.isFocusable)
                }
            }
            panes.place(1200, 600)
            assertArrayEquals(original, panes.savedWidths(), 0f)
            assertEquals(90, panes.part(R.id.adaptive_folder_rail).width)
            assertEquals(350, feed.width)
        } finally {
            panes.release()
        }
    }

    private fun AppCompatActivity.mount(rtl: Boolean = false): AdaptiveMailPanes {
        setContentView(R.layout.split_message_list)
        return requireNotNull(findViewById<AdaptiveMailPanes>(R.id.container)).apply {
            layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            place(1200, 600)
        }
    }

    private fun AdaptiveMailPanes.part(id: Int): View = requireNotNull(findViewById<View>(id))

    private val View.visibleWidth: Int get() = if (isShown) width else 0

    private fun AdaptiveMailPanes.place(width: Int, height: Int) {
        measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
        )
        layout(0, 0, width, height)
    }

    private fun AdaptiveMailPanes.drag(start: Int, delta: Int) {
        val down = SystemClock.uptimeMillis()
        val events = listOf(
            MotionEvent.ACTION_DOWN to start,
            MotionEvent.ACTION_MOVE to start + delta,
            MotionEvent.ACTION_UP to start + delta,
        )
        for ((action, x) in events) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x.toFloat(), height / 2f, 0)
            try {
                assertTrue(dispatchTouchEvent(event))
            } finally {
                event.recycle()
            }
        }
        place(width, height)
    }

    private fun withActivity(block: (AppCompatActivity) -> Unit) {
        Robolectric.buildActivity(AppCompatActivity::class.java).use { host ->
            host.get().setTheme(R.style.Theme_Email_Light)
            host.setup()
            block(host.get())
        }
    }
}
