package app.smallthings.email.feature.navigation.drawer.dropdown.ui

import android.app.Activity
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.recyclerview.widget.RecyclerView
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import app.smallthings.email.feature.navigation.drawer.api.R as DrawerApiR
import app.smallthings.email.feature.navigation.drawer.dropdown.R
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeDrawerContentMotionTest {
    @get:Rule val visibleWindow = RobolectricVisibleWindowRule()

    @Test fun `opening and closing use opposite full-height vertical trajectories`() = withClock(1f) {
        withHost { host ->
            val motion = NativeDrawerContentMotion(host)
            val old = pane(host)
            val next = pane(host)
            motion.start(old, next, opening = true, animate = true)
            assertEquals(-host.height.toFloat(), next.translationY, 0f)
            assertEquals(0f, old.translationY, 0f)
            idle(160)
            assertTrue(old.translationY > 0f && old.translationY < host.height)
            assertTrue(next.translationY < 0f && next.translationY > -host.height)
            idle(400)
            assertNull(old.parent)
            assertEquals(0f, next.translationY, 0f)
            val back = pane(host)
            motion.start(next, back, opening = false, animate = true)
            assertEquals(host.height.toFloat(), back.translationY, 0f)
            idle(160)
            assertTrue(next.translationY < 0f)
            assertTrue(back.translationY > 0f)
            motion.finish()
            assertNull(next.parent)
            assertEquals(0f, back.translationY, 0f)
        }
    }

    @Test fun `zero scale removes outgoing pane immediately`() = withClock(0f) {
        withHost { host ->
            val motion = NativeDrawerContentMotion(host)
            val old = pane(host)
            val next = pane(host)
            motion.start(old, next, opening = true, animate = true)
            assertNull(old.parent)
            assertEquals(1, host.childCount)
            assertEquals(0f, next.translationY, 0f)
        }
    }

    @Test fun `rapid reversal retires prior callbacks and leaves only current pane`() = withClock(0.5f) {
        withHost { host ->
            val motion = NativeDrawerContentMotion(host)
            val first = pane(host)
            val second = pane(host)
            motion.start(first, second, opening = true, animate = true)
            idle(32)
            val firstOffset = first.translationY
            val secondOffset = second.translationY
            val third = pane(host)
            motion.start(second, third, opening = false, animate = true)
            assertEquals(secondOffset, second.translationY, 0f)
            assertEquals(firstOffset, third.translationY, 0.001f)
            assertNull(first.parent)
            idle(400)
            assertNull(second.parent)
            assertSame(third, host.getChildAt(0))
            assertEquals(1, host.childCount)
            assertEquals(0f, third.translationY, 0f)
        }
    }

    @Test fun `settling interruption restores current pane and cancels later movement`() = withClock(1f) {
        withHost { host ->
            val motion = NativeDrawerContentMotion(host)
            val old = pane(host)
            val next = pane(host)
            motion.start(old, next, opening = true, animate = true)
            idle(64)
            motion.finish()
            motion.finish()
            idle(400)
            assertNull(old.parent)
            assertSame(next, host.getChildAt(0))
            assertEquals(0f, next.translationY, 0f)
        }
    }

    @Test fun `actual drawer revokes outgoing actions and accessibility while new scene works`() = withClock(1f) {
        Robolectric.buildActivity(Activity::class.java).use { controller ->
            bootstrapWindow(controller)
            val events = mutableListOf<DrawerContract.Event>()
            val drawer = NativeDrawerView(controller.get(), events::add)
            controller.get().setContentView(drawer, ViewGroup.LayoutParams(320, 800))
            controller.windowFocusChanged(true)
            assertWindowReady(drawer)
            val initial = DrawerContract.State()
            drawer.render(initial)
            layout(drawer, 320, 800)
            val oldList = drawer.findViewById<RecyclerView>(DrawerApiR.id.navigation_drawer_native_list)
            val oldPane = oldList.parent as ViewGroup
            val settingsLabel = drawer.context.getString(R.string.navigation_drawer_dropdown_action_settings)
            val oldSettings = requireNotNull(findDescription(oldPane, settingsLabel))
            assertTrue(oldSettings.performClick())
            assertEquals(listOf(DrawerContract.Event.OnSettingsClick), events)
            events.clear()

            drawer.render(initial.copy(showAccountSelection = true))
            val currentList = drawer.findViewById<RecyclerView>(DrawerApiR.id.navigation_drawer_native_list)
            val currentPane = currentList.parent as ViewGroup
            assertNotSame(oldPane, currentPane)
            assertEquals(View.NO_ID, oldList.id)
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, oldPane.importantForAccessibility)
            oldSettings.performClick()
            oldPane.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER))
            assertTrue(events.isEmpty())
            requireNotNull(findDescription(currentPane, settingsLabel)).performClick()
            assertEquals(listOf(DrawerContract.Event.OnSettingsClick), events)
            assertTrue(currentPane.translationY < 0f)
            idle(400)
            assertNull(oldPane.parent)
            assertEquals(0f, currentPane.translationY, 0f)
        }
    }

    private fun bootstrapWindow(controller: ActivityController<Activity>) {
        val paused = ShadowChoreographer.isPaused()
        try {
            // Finish ordinary window startup before creating any motion actors.
            ShadowChoreographer.setPaused(false)
            controller.setup().visible().windowFocusChanged(true)
        } finally {
            ShadowChoreographer.setPaused(paused)
        }
        assertWindowReady(controller.get().window.decorView)
    }

    private fun assertWindowReady(view: View) {
        assertTrue("window content must attach", view.isAttachedToWindow)
        assertTrue("window content and ancestors must be shown", view.isShown)
        assertEquals("window must be visible", View.VISIBLE, view.windowVisibility)
        assertTrue("window must have real focus", view.hasWindowFocus())
    }

    private fun pane(parent: FrameLayout) = View(parent.context).also {
        parent.addView(it, FrameLayout.LayoutParams(-1, -1))
    }
    private fun findDescription(view: View, value: String): View? {
        if (view.contentDescription?.toString() == value) return view
        if (view is ViewGroup) for (index in 0 until view.childCount) {
            findDescription(view.getChildAt(index), value)?.let { return it }
        }
        return null
    }
    private fun layout(view: View, width: Int, height: Int) {
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, width, height)
    }
    private fun withHost(block: (FrameLayout) -> Unit) {
        Robolectric.buildActivity(Activity::class.java).use { controller ->
            bootstrapWindow(controller)
            val host = FrameLayout(controller.get())
            controller.get().setContentView(host, ViewGroup.LayoutParams(320, 600))
            controller.windowFocusChanged(true)
            assertWindowReady(host)
            layout(host, 320, 600)
            block(host)
        }
    }
    private fun idle(millis: Long) {
        require(millis >= 0)
        val looper = shadowOf(Looper.getMainLooper())
        val start = android.os.SystemClock.uptimeMillis()
        var remaining = millis
        if (remaining == 0L) looper.idleFor(Duration.ZERO)
        // Paused vsync needs each frame, while the total requested duration stays unchanged.
        while (remaining > 0) {
            val step = minOf(16L, remaining)
            looper.idleFor(Duration.ofMillis(step))
            remaining -= step
        }
        assertEquals("frame stepping must not change elapsed time", start + millis, android.os.SystemClock.uptimeMillis())
    }
    private fun withClock(scale: Float, block: () -> Unit) {
        val type = android.animation.ValueAnimator::class.java
        val originalScale = type.getDeclaredMethod("getDurationScale").invoke(null) as Float
        val setter = type.getDeclaredMethod("setDurationScale", java.lang.Float.TYPE)
        val framePaused = ShadowChoreographer.isPaused()
        val frameDelay = ShadowChoreographer.getFrameDelay()
        try {
            ShadowChoreographer.setPaused(true)
            ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
            setter.invoke(null, scale)
            block()
        } finally {
            try { setter.invoke(null, originalScale) } finally {
                ShadowChoreographer.setFrameDelay(frameDelay)
                ShadowChoreographer.setPaused(framePaused)
            }
        }
    }
}
