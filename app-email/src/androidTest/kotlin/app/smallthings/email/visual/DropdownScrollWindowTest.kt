package app.smallthings.email.visual

import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import androidx.core.view.children
import androidx.core.view.descendants
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.smallthings.email.core.ui.theme.api.ReverbDropdownOwner
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import smallthingz.ui.common.DropdownContent
import smallthingz.ui.common.DropdownField
import smallthingz.ui.components.NativeDropdown

@RunWith(AndroidJUnit4::class)
class DropdownScrollWindowTest {
    @Test
    fun longListRetiresOffscreenRowsAndCommitsVisibleIdentity() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("visualCapture") == "true")
        check(args.getString("visualDisplayIsolation") == "private-own-focus")
        check(args.getString("visualFixtureScope") == "synthetic-dropdown-window")
        check(args.getString("visualFixture") == "dropdown-long-window")
        check(args.getString("visualSourceRevision")?.matches(Regex("[a-f0-9]{40}")) == true)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        VisualFixtureAdapter.assertEmptyFixture(context)
        val capture = WindowCapture(instrumentation) { VisualFixtureAdapter.assertEmptyFixture(context) }
        IsolatedVisualDisplay.runIfRequested {
            val activity = IsolatedVisualDisplay.startActivity(Intent().apply {
                component = ComponentName(VisualFixtureAdapter.expectedPackage, "app.smallthings.email.visual.VisualFixtureActivity")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
            val decor = activity.window.decorView as ViewGroup
            lateinit var owner: ReverbDropdownOwner
            lateinit var field: DropdownField<Int>
            val commits = mutableListOf<Int>()
            val content = DropdownContent("Folders", 500, (0 until 1000).toList()) { "Folder " + it }
            capture.onMain {
                val frame = FrameLayout(activity)
                activity.setContentView(frame)
                owner = ReverbDropdownOwner(frame)
                field = owner.field(activity, content) { value ->
                    commits.add(value)
                    field.bind(content.copy(selected = value))
                }
                frame.addView(field.view, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
            }
            fun <T : Any> await(label: String, read: () -> T?): T {
                val until = SystemClock.uptimeMillis() + 12_000
                do {
                    capture.onMain(read)?.let { return it }
                    SystemClock.sleep(16)
                } while (SystemClock.uptimeMillis() < until)
                error("Timed out waiting for " + label)
            }
            fun guard() = IsolatedVisualDisplay.beforeLocalInput(activity, decor)
            fun open(): ViewGroup {
                await("focused trigger") { field.view.takeIf { it.isLaidOut && !it.isLayoutRequested && it.hasWindowFocus() } }
                capture.onMain { guard(); check(field.view.performClick()) }
                return await("number picker") {
                    decor.descendants.filterIsInstance<ViewGroup>().firstOrNull {
                        it.accessibilityPaneTitle == content.label
                    }?.descendants?.filterIsInstance<ViewGroup>()?.firstOrNull {
                        it.createAccessibilityNodeInfo().className == "android.widget.NumberPicker" && it.isLaidOut
                    }
                }
            }
            var peakRows = 0
            fun centered(wheel: ViewGroup, id: Int): NativeDropdown<*> = await("Folder " + id + " at the anchor") {
                val anchor = IntArray(2).also(field.view::getLocationOnScreen)
                val budget = wheel.height / field.view.height + 5
                check(wheel.childCount in 1..budget) { "Mounted " + wheel.childCount + " rows with budget " + budget }
                peakRows = maxOf(peakRows, wheel.childCount)
                wheel.children.filterIsInstance<NativeDropdown<*>>().singleOrNull { row ->
                    val at = IntArray(2).also(row::getLocationOnScreen)
                    row.isFocusable && row.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_YES &&
                        at.contentEquals(anchor) && row.createAccessibilityNodeInfo().contentDescription.toString() == "Folder " + id
                }
            }
            fun dragOneRow(wheel: ViewGroup, row: View) {
                guard()
                val x = wheel.width * .5f
                val y = row.translationY + row.height * .5f
                val down = SystemClock.uptimeMillis()
                for ((step, action) in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP).withIndex()) {
                    val localY = if (step == 0) y else y - row.height
                    check(localY in 0f..wheel.height.toFloat())
                    val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, localY, 0)
                    try { check(wheel.dispatchTouchEvent(event)) } finally { event.recycle() }
                }
            }
            try {
                val wheel = open()
                val retained = centered(wheel, 500)
                var current = 500
                repeat(12) {
                    val row = centered(wheel, current)
                    capture.onMain { dragOneRow(wheel, row) }
                    current++
                }
                centered(wheel, current)
                capture.onMain {
                    guard()
                    check(!retained.isAttachedToWindow && !retained.performClick() && commits.isEmpty())
                    for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                        check(decor.dispatchKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_DPAD_DOWN)))
                    }
                }
                current++
                val fresh = centered(wheel, current)
                capture.onMain {
                    guard()
                    check(fresh.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
                }
                await("committed typed choice") { true.takeIf { !wheel.isAttachedToWindow && commits == listOf(current) } }
                val reopened = open()
                val selected = centered(reopened, current)
                capture.onMain {
                    guard()
                    check(selected.isSelected)
                    for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                        check(decor.dispatchKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_BACK)))
                    }
                }
                await("cancelled wheel") { true.takeIf { !reopened.isAttachedToWindow && !owner.isExpanded && commits == listOf(current) } }
                instrumentation.sendStatus(0, Bundle().apply {
                    putString("dropdownScrollWindow", "options=1000 peakMounted=$peakRows committed=$current staleRejected=true back=true")
                })
            } finally {
                capture.onMain { field.close(); owner.close() }
            }
        }
    }
}
