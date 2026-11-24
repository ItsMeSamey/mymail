package app.smallthings.email.compat.feature.account.server.settings.ui.common

import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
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
import smallthingz.ui.components.NativeDropdown
import smallthingz.ui.components.NativeSegmentedChoice

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class NativeServerChoiceFieldTest {
    private enum class ServerChoice { FIRST, SECOND, THIRD }

    @Test
    fun `protocol text has gutters on a phone and switches to a single dropdown when narrow`() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        val activity = controller.get()
        val hostContent = activity.findViewById<FrameLayout>(android.R.id.content)
        val dropdowns = ReverbDropdownOwner(hostContent)
        val choices = listOf("IMAP", "POP3")
        val info = activity.applicationInfo
        val previousFlags = info.flags
        val previousTargetSdk = info.targetSdkVersion
        info.flags = previousFlags or android.content.pm.ApplicationInfo.FLAG_SUPPORTS_RTL
        info.targetSdkVersion = 28
        val field = NativeServerChoiceField(activity, dropdowns, activity, "Protocol", { choices }, { choices.last() }, { it }, {})
        try {
            val density = activity.resources.displayMetrics.density
            activity.setContentView(field)
            assertThat(field.isAttachedToWindow).isTrue()
            field.setPaddingRelative((4 * density).toInt(), 0, (8 * density).toInt(), 0)
            field.measure(
                View.MeasureSpec.makeMeasureSpec((328 * density).toInt(), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )
            field.layout(0, 0, field.measuredWidth, field.measuredHeight)
            val segments = field.choices()
            val dropdown = field.descendants().filterIsInstance<NativeDropdown<*>>().single()
            assertThat(dropdown.visibility).isEqualTo(View.GONE)
            assertThat(segments.childCount).isEqualTo(choices.size)
            for (index in choices.indices) {
                val chip = segments.getChildAt(index) as TextView
                assertThat(chip.paddingStart >= (8 * density).toInt()).isTrue()
                assertThat(chip.paddingEnd >= (8 * density).toInt()).isTrue()
                assertThat(chip.width >= chip.paint.measureText(choices[index]).toInt() +
                    chip.paddingStart + chip.paddingEnd).isTrue()
            }
            field.layoutDirection = View.LAYOUT_DIRECTION_RTL
            field.measure(
                View.MeasureSpec.makeMeasureSpec((328 * density).toInt(), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )
            assertThat(field.paddingLeft).isEqualTo((8 * density).toInt())
            assertThat(dropdown.visibility).isEqualTo(View.GONE)
            field.measure(
                View.MeasureSpec.makeMeasureSpec((90 * density).toInt(), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )
            assertThat(dropdown.visibility).isEqualTo(View.VISIBLE)
        } finally {
            info.flags = previousFlags
            info.targetSdkVersion = previousTargetSdk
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
        val field = NativeServerChoiceField(activity, dropdowns, activity, "Security", { labels.keys.toList() },
            { ServerChoice.THIRD }, labels::getValue, { requests += it })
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
            activity.setContentView(field)
            val dropdown = field.descendants().filterIsInstance<NativeDropdown<*>>().single()
            awaitFrames("Dropdown must be laid out in the real content window") {
                dropdown.isShown && dropdown.width > 0 && dropdown.height > 0 && !dropdown.isLayoutRequested
            }
            assertThat(field.choices().isShown).isEqualTo(false)
            fun overlay() = hostContent.getChildAt(hostContent.childCount - 1) as ViewGroup
            fun key(code: Int) {
                val pane = overlay()
                assertThat(pane.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))).isTrue()
                assertThat(pane.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))).isTrue()
            }
            fun browseToStartTls(): View {
                assertThat(dropdown.performClick()).isTrue()
                assertThat(dropdowns.isExpanded).isTrue()
                val rows = overlay().descendants().filterIsInstance<NativeDropdown<*>>().toList()
                val original = rows.single { it.isSelected }
                val target = rows.single { it.createAccessibilityNodeInfo().contentDescription == "StartTLS" }
                // The wheel rotates its option order when the anchor is near a window edge.
                val steps = rows.indexOf(target) - rows.indexOf(original)
                check(steps != 0)
                val direction = if (steps < 0) KeyEvent.KEYCODE_DPAD_UP else KeyEvent.KEYCODE_DPAD_DOWN
                repeat(abs(steps)) { key(direction) }
                val anchor = IntArray(2).also(dropdown::getLocationOnScreen)
                val position = IntArray(2)
                awaitFrames("StartTLS must be actionable at the anchor") {
                    target.getLocationOnScreen(position)
                    target.isShown && target.isFocusable && target.importantForAccessibility ==
                        View.IMPORTANT_FOR_ACCESSIBILITY_YES && position.contentEquals(anchor)
                }
                return target
            }

            browseToStartTls()
            assertThat(requests).isEqualTo(emptyList<ServerChoice>())
            key(KeyEvent.KEYCODE_BACK)
            awaitFrames("Back must release the overlay") { !dropdowns.isExpanded }
            assertThat(requests).isEqualTo(emptyList<ServerChoice>())
            assertThat(browseToStartTls().performClick()).isTrue()
            assertThat(requests).isEqualTo(listOf(ServerChoice.SECOND))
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
            assertInteractive(field)
            val choices = field.choices()
            choices.getChildAt(1).performClick()
            assertThat(requests).isEqualTo(listOf(ServerChoice.SECOND))

            // Both translated labels still collide. Reordering must follow the values, not their positions.
            options = listOf(ServerChoice.SECOND, ServerChoice.FIRST)
            translatedLabel = "Identical translated label"
            field.bind()
            field.bind(enabled = false)
            field.bind(enabled = true)
            layout(field)
            assertThat(requests).isEqualTo(listOf(ServerChoice.SECOND))
            choices.getChildAt(1).performClick()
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
            assertInteractive(field)
            val second = field.choices().getChildAt(1)

            host.removeView(field)
            second.performClick()
            assertThat(requests).isEqualTo(emptyList<ServerChoice>())

            host.addView(field)
            layout(host)
            assertInteractive(field)
            second.performClick()
            assertThat(requests).isEqualTo(listOf(ServerChoice.SECOND))

            field.close()
            second.performClick()
            assertThat(requests).isEqualTo(listOf(ServerChoice.SECOND))
        } finally {
            field.close()
            dropdowns.close()
            activity.setContentView(FrameLayout(activity))
            controller.pause().stop().destroy()
        }
    }

    private fun assertInteractive(view: View) {
        assertThat(view.isAttachedToWindow).isTrue()
        assertThat(view.isShown).isTrue()
        assertThat(view.hasWindowFocus()).isTrue()
        assertThat(view.choices().acceptsNativeInput).isTrue()
    }

    private fun View.choices(): NativeSegmentedChoice =
        descendants().filterIsInstance<NativeSegmentedChoice>().single()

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
