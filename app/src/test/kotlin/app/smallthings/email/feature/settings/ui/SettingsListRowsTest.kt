package app.smallthings.email.legacy.ui.settings

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import androidx.core.view.descendants
import app.smallthings.email.legacy.ui.managefolders.FolderListAdapter
import app.smallthings.email.legacy.ui.managefolders.FolderListItem
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.smallthingz.ui.SettingsActionRow

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class SettingsListRowsTest {
    @Test
    fun folderRebindRetiresPointerAndKeyboardActivation() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val root = FrameLayout(activity)
            activity.setContentView(root)
            controller.visible().windowFocusChanged(true)
            val holder = FolderListAdapter.ViewHolder(root)
            val row = root.descendants.filterIsInstance<SettingsActionRow>().single()
            val activated = mutableListOf<Long>()
            fun bind(id: Long) {
                val item = FolderListItem(id, android.R.drawable.ic_menu_agenda, "Folder $id", first = true, last = true)
                holder.bind(item) { activated += id }
            }
            bind(41)
            val panel = row.parent as View
            assertThat(panel.paddingStart).isEqualTo(row.sectionSideInset)
            assertThat(panel.paddingEnd).isEqualTo(row.sectionSideInset)
            assertThat(panel.paddingBottom).isEqualTo(row.sectionGap)
            root.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
            root.layout(0, 0, root.measuredWidth, root.measuredHeight)
            val down = SystemClock.uptimeMillis()
            fun touch(action: Int) {
                val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, 12f, 12f, 0)
                try {
                    val handled = row.dispatchTouchEvent(event)
                    if (action == MotionEvent.ACTION_DOWN) assertThat(handled).isTrue()
                } finally {
                    event.recycle()
                }
            }
            touch(MotionEvent.ACTION_DOWN)
            bind(52)
            touch(MotionEvent.ACTION_UP)
            shadowOf(Looper.getMainLooper()).idle()
            assertThat(activated).isEqualTo(emptyList())

            assertThat(row.performClick()).isTrue()
            assertThat(activated).isEqualTo(listOf(52L))
            activated.clear()
            assertThat(row.requestFocusFromTouch()).isTrue()
            assertThat(row.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SPACE))).isTrue()
            holder.unbind()
            bind(52)
            row.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_SPACE))
            assertThat(activated).isEqualTo(emptyList())
            assertThat(row.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null)).isTrue()
            assertThat(activated).isEqualTo(listOf(52L))
            holder.unbind()
            assertThat(row.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null)).isFalse()
        }
    }
}
