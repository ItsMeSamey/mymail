package app.smallthings.email.compat.feature.account.server.settings.ui.common

import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.fragment.app.FragmentActivity
import app.smallthings.email.core.ui.theme.api.ReverbDropdownOwner
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isTrue
import java.time.Duration
import kotlin.math.abs
import kotlin.test.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowChoreographer
import org.smallthingz.ui.NativeChoiceField

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeServerChoiceFieldTest {
    private enum class ServerChoice { FIRST, SECOND, THIRD }

    @Test
    fun `editable protocol uses the shared dropdown at both phone and narrow widths`() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        val activity = controller.get()
        val dropdowns = ReverbDropdownOwner(activity.findViewById(android.R.id.content))
        val choices = listOf("IMAP", "POP3")
        val field = NativeServerChoiceField(activity, dropdowns, activity, "Protocol", { choices }, { choices.last() }, { it }, {})
        try {
            activity.setContentView(field)
            val dropdown = field.trigger()
            for (width in listOf(328, 90)) {
                val pixels = (width * activity.resources.displayMetrics.density).toInt()
                field.measure(View.MeasureSpec.makeMeasureSpec(pixels, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                field.layout(0, 0, field.measuredWidth, field.measuredHeight)
                assertThat(dropdown.isShown).isTrue()
                assertThat(dropdown.width in 1..pixels).isTrue()
            }
        } finally {
            field.close()
            dropdowns.close()
            activity.setContentView(FrameLayout(activity))
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun `three security choices expose an owned dropdown and dispatch its typed option`() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        controller.windowFocusChanged(true)
        val activity = controller.get()
        val hostContent = activity.findViewById<FrameLayout>(android.R.id.content)
        val dropdowns = ReverbDropdownOwner(hostContent)
        val requests = mutableListOf<ServerChoice>()
        val labels = mapOf(ServerChoice.FIRST to "None", ServerChoice.SECOND to "StartTLS", ServerChoice.THIRD to "SSL/TLS")
        var selected = ServerChoice.THIRD
        lateinit var field: NativeServerChoiceField<ServerChoice>
        field = NativeServerChoiceField(activity, dropdowns, activity, "Security", { labels.keys.toList() },
            { selected }, labels::getValue) {
            requests += it
            selected = it
            field.bind()
        }
        val wasPaused = ShadowChoreographer.isPaused()
        val previousDelay = ShadowChoreographer.getFrameDelay()
        val frame = Duration.ofMillis(16)
        try {
            // Focus the host before pausing vsync. Each stepped callback gets a later frame timestamp.
            ShadowChoreographer.setPaused(true)
            ShadowChoreographer.setFrameDelay(frame)
            fun awaitFrames(reason: String, ready: () -> Boolean) {
                repeat(40) {
                    if (ready()) return
                    shadowOf(Looper.getMainLooper()).idleFor(frame)
                }
                check(ready()) { reason }
            }
            val form = FrameLayout(activity)
            form.addView(field, FrameLayout.LayoutParams(-1, -2).apply {
                rightMargin = (40 * activity.resources.displayMetrics.density).toInt()
            })
            activity.setContentView(form)
            val dropdown = field.trigger()
            awaitFrames("Dropdown must be laid out in the real content window") {
                dropdown.isShown && dropdown.width > 0 && dropdown.height > 0 && !dropdown.isLayoutRequested
            }
            fun overlay() = hostContent.getChildAt(hostContent.childCount - 1) as ViewGroup
            fun key(code: Int) {
                val pane = overlay()
                assertThat(pane.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))).isTrue()
                assertThat(pane.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))).isTrue()
            }
            fun browseTo(choice: ServerChoice): View {
                assertThat(dropdown.performClick()).isTrue()
                assertThat(dropdowns.isExpanded).isTrue()
                val rows = overlay().descendants().filter { it.contentDescription?.toString() in labels.values }.toList()
                val original = rows.single { it.isSelected }
                assertThat(original.createAccessibilityNodeInfo().contentDescription.toString()).isEqualTo(labels.getValue(selected))
                val target = rows.single { it.createAccessibilityNodeInfo().contentDescription == labels.getValue(choice) }
                // The wheel rotates its option order when the anchor is near a window edge.
                val steps = rows.indexOf(target) - rows.indexOf(original)
                check(steps != 0)
                val direction = if (steps < 0) KeyEvent.KEYCODE_DPAD_UP else KeyEvent.KEYCODE_DPAD_DOWN
                repeat(abs(steps)) { key(direction) }
                val anchor = IntArray(2).also(dropdown::getLocationOnScreen)
                val position = IntArray(2)
                awaitFrames("$choice must be actionable at the anchor") {
                    target.getLocationOnScreen(position)
                    target.isShown && target.isFocusable && target.importantForAccessibility ==
                        View.IMPORTANT_FOR_ACCESSIBILITY_YES && position.contentEquals(anchor)
                }
                return target
            }

            browseTo(ServerChoice.SECOND)
            key(KeyEvent.KEYCODE_ESCAPE)
            awaitFrames("Escape must release the overlay") { !dropdowns.isExpanded }
            assertThat(requests).isEqualTo(emptyList<ServerChoice>())

            browseTo(ServerChoice.SECOND)
            assertThat(requests).isEqualTo(emptyList<ServerChoice>())
            key(KeyEvent.KEYCODE_BACK)
            val afterBack = listOf(ServerChoice.SECOND)
            assertThat(requests).isEqualTo(afterBack)
            awaitFrames("Back must release the overlay") { !dropdowns.isExpanded }
            assertThat(requests).isEqualTo(afterBack)

            val clicked = browseTo(ServerChoice.FIRST)
            assertThat(requests).isEqualTo(afterBack)
            assertThat(clicked.performClick()).isTrue()
            val afterClick = afterBack + ServerChoice.FIRST
            assertThat(requests).isEqualTo(afterClick)
            awaitFrames("Selection must release the overlay") { !dropdowns.isExpanded }
            assertThat(requests).isEqualTo(afterClick)

            browseTo(ServerChoice.THIRD)
            assertThat(requests).isEqualTo(afterClick)
            val pane = overlay()
            val origin = IntArray(2).also(pane::getLocationOnScreen)
            val anchor = IntArray(2).also(dropdown::getLocationOnScreen)
            // The form margin leaves a real scrim target to the right of the anchored wheel.
            val x = pane.width - 2f
            val y = anchor[1] - origin[1] + dropdown.height / 2f
            check(origin[0] + x > anchor[0] + dropdown.width && y >= 0 && y < pane.height)
            val down = SystemClock.uptimeMillis()
            fun touch(action: Int) {
                val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
                try {
                    assertThat(pane.dispatchTouchEvent(event)).isTrue()
                } finally {
                    event.recycle()
                }
            }
            touch(MotionEvent.ACTION_DOWN)
            assertThat(requests).isEqualTo(afterClick)
            touch(MotionEvent.ACTION_UP)
            val afterOutside = afterClick + ServerChoice.THIRD
            assertThat(requests).isEqualTo(afterOutside)
            awaitFrames("Outside dismissal must release the overlay") { !dropdowns.isExpanded }
            assertThat(requests).isEqualTo(afterOutside)
        } finally {
            try {
                field.close()
                dropdowns.close()
                activity.setContentView(FrameLayout(activity))
                controller.pause().stop().destroy()
            } finally {
                ShadowChoreographer.setFrameDelay(previousDelay)
                ShadowChoreographer.setPaused(wasPaused)
            }
        }
    }

    @Test
    fun `same display labels and reordered options retain typed callback identity without bind events`() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val activity = controller.get()
        val hostContent = activity.findViewById<FrameLayout>(android.R.id.content)
        val dropdowns = ReverbDropdownOwner(hostContent)
        // ActivityController drains the paused looper. Focus the empty window before
        // native animation owners attach, while retaining the real window input gate.
        controller.windowFocusChanged(true)
        val requests = mutableListOf<ServerChoice>()
        var options = listOf(ServerChoice.FIRST, ServerChoice.SECOND)
        var selected = ServerChoice.FIRST
        var translatedLabel = "Same label"
        lateinit var field: NativeServerChoiceField<ServerChoice>
        field = NativeServerChoiceField(
            activity, dropdowns, activity, "Protocol", { options }, { selected }, { translatedLabel },
        ) {
            requests += it
            selected = it
            field.bind()
        }
        try {
            activity.setContentView(field)
            layout(field)
            fun selectOther() {
                val trigger = field.trigger()
                assertThat(trigger.performClick()).isTrue()
                assertThat(dropdowns.isExpanded).isTrue()
                val pane = hostContent.getChildAt(hostContent.childCount - 1) as ViewGroup
                val rows = pane.descendants().filter { it.contentDescription?.toString() == translatedLabel }.toList()
                val current = rows.single { it.isSelected }
                val other = rows.single { !it.isSelected }
                val key = if (rows.indexOf(current) < rows.indexOf(other)) KeyEvent.KEYCODE_DPAD_DOWN else KeyEvent.KEYCODE_DPAD_UP
                for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                    assertThat(pane.dispatchKeyEvent(KeyEvent(action, key))).isTrue()
                }
                assertThat(pane.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))).isTrue()
                assertThat(pane.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK))).isTrue()
                repeat(30) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }
            }
            selectOther()
            assertThat(requests).isEqualTo(listOf(ServerChoice.SECOND))
            options = listOf(ServerChoice.SECOND, ServerChoice.FIRST)
            translatedLabel = "Identical translated label"
            field.bind()
            field.bind(enabled = false)
            field.bind(enabled = true)
            layout(field)
            assertThat(requests).isEqualTo(listOf(ServerChoice.SECOND))
            selectOther()
            assertThat(requests).isEqualTo(listOf(ServerChoice.SECOND, ServerChoice.FIRST))
        } finally {
            field.close()
            dropdowns.close()
            activity.setContentView(FrameLayout(activity))
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun `detached choices reject callbacks and retained field works after reattach until closed`() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val activity = controller.get()
        val hostContent = activity.findViewById<FrameLayout>(android.R.id.content)
        val dropdowns = ReverbDropdownOwner(hostContent)
        // ActivityController drains the paused looper. Focus the empty window before
        // native animation owners attach, while retaining the real window input gate.
        controller.windowFocusChanged(true)
        val requests = mutableListOf<ServerChoice>()
        val host = FrameLayout(activity)
        val field = NativeServerChoiceField(
            activity, dropdowns, activity, "Protocol",
            { listOf(ServerChoice.FIRST, ServerChoice.SECOND) },
            { ServerChoice.FIRST }, { "Same label" }, { requests += it },
        )
        try {
            host.addView(field)
            activity.setContentView(host)
            layout(host)
            val trigger = field.trigger()
            host.removeView(field)
            trigger.performClick()
            assertThat(dropdowns.isExpanded).isEqualTo(false)
            host.addView(field)
            layout(host)
            assertThat(trigger.performClick()).isTrue()
            assertThat(dropdowns.isExpanded).isTrue()
            field.close()
            assertThat(dropdowns.isExpanded).isEqualTo(false)
            trigger.performClick()
            assertThat(dropdowns.isExpanded).isEqualTo(false)
            assertThat(requests).isEqualTo(emptyList<ServerChoice>())
        } finally {
            field.close()
            dropdowns.close()
            activity.setContentView(FrameLayout(activity))
            controller.pause().stop().destroy()
        }
    }

    private fun View.trigger(): View = descendants().filterIsInstance<NativeChoiceField>().single().inputTarget

    private fun View.descendants(): Sequence<View> = sequence {
        yield(this@descendants)
        if (this@descendants is ViewGroup) {
            for (index in 0 until childCount) yieldAll(getChildAt(index).descendants())
        }
    }

    private fun layout(view: View) {
        view.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.AT_MOST),
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
    }
}
