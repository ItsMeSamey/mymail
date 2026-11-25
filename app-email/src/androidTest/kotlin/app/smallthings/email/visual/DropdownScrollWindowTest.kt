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
import android.widget.OverScroller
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
            fun releaseState(wheel: ViewGroup): String {
                IsolatedVisualDisplay.checkActivity(activity)
                check(wheel.rootView === decor && wheel.isAttachedToWindow && decor.hasWindowFocus())
                val anchor = IntArray(2).also(field.view::getLocationOnScreen)
                val nearest = wheel.children.filterIsInstance<NativeDropdown<*>>().minByOrNull { row ->
                    kotlin.math.abs(IntArray(2).also(row::getLocationOnScreen)[1] - anchor[1])
                }
                val label = nearest?.createAccessibilityNodeInfo()?.contentDescription
                // These private names belong to the exact unminified native library under test.
                // Absence is reported independently of the strict visible-identity assertion.
                val motion = runCatching {
                    fun value(name: String) = wheel.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(wheel)
                    val scroller = value("scroller") as? OverScroller
                    "flinging=" + value("flinging") + " velocity=" + scroller?.currVelocity +
                        " destinationPx=" + scroller?.finalY + " rowHeight=" + field.view.height
                }.getOrElse { "motionUnavailable=" + it.javaClass.simpleName }
                return "nearest=$label mounted=" + wheel.childCount + " " + motion
            }
            fun dragOneRow(wheel: ViewGroup, row: View, reportRelease: Boolean): String? {
                val (x, y, height) = capture.onMain {
                    guard()
                    check(row.parent === wheel && wheel.rootView === decor)
                    Triple(wheel.width * .5f, row.translationY + row.height * .5f, row.height)
                }
                var downTime = 0L
                fun dispatch(action: Int, fraction: Float): String? = capture.onMain {
                    guard()
                    check(wheel.isAttachedToWindow && wheel.rootView === decor && wheel.hasWindowFocus())
                    val now = SystemClock.uptimeMillis()
                    if (action == MotionEvent.ACTION_DOWN) downTime = now
                    val localY = y - height * fraction
                    check(localY in 0f..wheel.height.toFloat())
                    val event = MotionEvent.obtain(downTime, now, action, x, localY, 0)
                    try { check(wheel.dispatchTouchEvent(event)) } finally { event.recycle() }
                    if (reportRelease && action == MotionEvent.ACTION_UP) releaseState(wheel) else null
                }
                dispatch(MotionEvent.ACTION_DOWN, 0f)
                for (step in 1..4) {
                    SystemClock.sleep(32)
                    dispatch(MotionEvent.ACTION_MOVE, step / 4f)
                }
                // Hold the finger still before release so this interaction measures one row.
                repeat(4) {
                    SystemClock.sleep(36)
                    dispatch(MotionEvent.ACTION_MOVE, 1f)
                }
                return dispatch(MotionEvent.ACTION_UP, 1f)
            }
            try {
                val wheel = open()
                val retained = centered(wheel, 500)
                var current = 500
                repeat(12) {
                    val row = try {
                        centered(wheel, current)
                    } catch (failure: IllegalStateException) {
                        runCatching { capture.onMain { releaseState(wheel) } }
                            .onSuccess { failure.addSuppressed(AssertionError("Expected Folder $current: $it")) }
                            .onFailure(failure::addSuppressed)
                        throw failure
                    }
                    val release = dragOneRow(wheel, row, reportRelease = current == 500)
                    if (release != null) instrumentation.sendStatus(0, Bundle().apply { putString("emailDropdownRelease", release) })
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
