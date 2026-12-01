package app.smallthings.email.feature.navigation.drawer.dropdown.ui

import android.animation.ValueAnimator
import android.app.Activity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import org.junit.Assert.*
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import app.smallthings.email.core.android.testing.advancePausedFrames
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeDrawerHeaderMotionTest {
    @get:Rule val visibleWindow = RobolectricVisibleWindowRule()

    @Test fun `header enters from physical right and retires left with fade`() = withClock(1f) {
        withHost { host ->
            val motion = NativeDrawerHeaderMotion(host)
            val old = pane(host)
            val next = pane(host)
            motion.start(old, next, motion.capture(old), animate = true)
            assertEquals(320f, next.translationX, 0f)
            assertEquals(0f, next.alpha, 0f)
            advancePausedFrames(80)
            assertTrue(next.translationX in 0f..319f)
            assertTrue(next.alpha > 0f && next.alpha < 1f)
            assertTrue(old.translationX < 0f)
            assertTrue(old.alpha > 0f && old.alpha < 1f)
            advancePausedFrames(2000)
            assertNull(old.parent)
            assertSame(next, host.getChildAt(0))
            assertEquals(0f, next.translationX, 0f)
            assertEquals(1f, next.alpha, 0f)
        }
    }

    @Test fun `header replacement preserves presented pose and velocity`() = withClock(0.5f) {
        withHost { host ->
            val motion = NativeDrawerHeaderMotion(host)
            val first = pane(host)
            val second = pane(host)
            motion.start(first, second, motion.capture(first), animate = true)
            advancePausedFrames(48)
            val before = motion.capture(second)
            assertTrue(before.offset > 0f && before.offset < 320f)
            assertTrue(before.offsetVelocity < 0f)
            assertTrue(before.alphaVelocity > 0f)
            val third = pane(host)
            motion.start(second, third, before, animate = true)
            val after = motion.capture(second)
            assertEquals(before.offset, after.offset, 0.001f)
            assertEquals(before.alpha, after.alpha, 0.001f)
            assertEquals(before.offsetVelocity, after.offsetVelocity, 0.01f)
            assertEquals(before.alphaVelocity, after.alphaVelocity, 0.01f)
            assertNull(first.parent)
            assertEquals(2, host.childCount)
            advancePausedFrames(2000)
            assertNull(second.parent)
            assertSame(third, host.getChildAt(0))
            assertEquals(1f, third.alpha, 0f)
        }
    }

    @Test fun `disabled system animations settle header and chevron immediately`() = withClock(0f) {
        withHost { host ->
            val motion = NativeDrawerHeaderMotion(host)
            val first = pane(host)
            val next = pane(host)
            motion.start(first, next, motion.capture(first), animate = true)
            assertNull(first.parent)
            assertEquals(0f, next.translationX, 0f)
            assertEquals(1f, next.alpha, 0f)
            val chevron = NativeDrawerChevronMotion(next)
            chevron.bind(expanded = true, animate = true)
            assertEquals(NativeDrawerChevronPose(180f), chevron.snapshot())
            advancePausedFrames(1000)
            assertEquals(180f, next.rotation, 0f)
        }
    }

    @Test fun `header finish cancels old frame ownership`() = withClock(1f) {
        withHost { host ->
            val motion = NativeDrawerHeaderMotion(host)
            val first = pane(host)
            val next = pane(host)
            motion.start(first, next, motion.capture(first), animate = true)
            advancePausedFrames(64)
            motion.finish()
            motion.finish()
            assertNull(first.parent)
            assertEquals(0f, next.translationX, 0f)
            assertEquals(1f, next.alpha, 0f)
            advancePausedFrames(1000)
            assertEquals(1, host.childCount)
            assertEquals(0f, next.translationX, 0f)
            assertEquals(1f, next.alpha, 0f)
        }
    }

    @Test fun `header detach retires outgoing and restores incoming identity`() = withClock(1f) {
        withHost { host ->
            val motion = NativeDrawerHeaderMotion(host)
            val first = pane(host)
            val next = pane(host)
            motion.start(first, next, motion.capture(first), animate = true)
            advancePausedFrames(64)
            (host.parent as ViewGroup).removeView(host)
            assertNull(first.parent)
            assertEquals(1, host.childCount)
            assertEquals(0f, next.translationX, 0f)
            assertEquals(1f, next.alpha, 0f)
            advancePausedFrames(1000)
            assertSame(next, host.getChildAt(0))
            assertEquals(0f, next.translationX, 0f)
        }
    }

    @Test fun `chevron retarget preserves value and velocity and same target does not restart`() = withClock(1f) {
        withHost { host ->
            val view = pane(host)
            val motion = NativeDrawerChevronMotion(view)
            motion.bind(expanded = false, animate = false)
            motion.bind(expanded = true, animate = true)
            advancePausedFrames(48)
            val before = motion.snapshot()
            assertTrue(before.value > 0f && before.value < 180f)
            assertTrue(before.velocity > 0f)
            motion.bind(expanded = true, animate = true)
            assertEquals(before, motion.snapshot())
            motion.bind(expanded = false, animate = true)
            assertEquals(before.value, motion.snapshot().value, 0.001f)
            assertEquals(before.velocity, motion.snapshot().velocity, 0.01f)
            advancePausedFrames(1000)
            assertEquals(NativeDrawerChevronPose(0f), motion.snapshot())
        }
    }

    @Test fun `rebuilt chevron resumes captured motion and detach settles`() = withClock(0.5f) {
        withHost { host ->
            val first = pane(host)
            val old = NativeDrawerChevronMotion(first)
            old.bind(expanded = false, animate = false)
            old.bind(expanded = true, animate = true)
            advancePausedFrames(32)
            val pose = old.snapshot()
            assertTrue(pose.value > 0f && pose.value < 180f)
            assertTrue(pose.velocity > 0f)
            old.finish()
            host.removeView(first)
            val next = pane(host)
            val replacement = NativeDrawerChevronMotion(next)
            replacement.bind(expanded = true, animate = true, initial = pose)
            assertEquals(pose.value, replacement.snapshot().value, 0.001f)
            assertEquals(pose.velocity, replacement.snapshot().velocity, 0.01f)
            host.removeView(next)
            assertEquals(NativeDrawerChevronPose(180f), replacement.snapshot())
            advancePausedFrames(1000)
            assertEquals(180f, next.rotation, 0f)
            assertEquals(180f, first.rotation, 0f)
        }
    }

    @Test fun `half system scale advances chevron further in the same elapsed interval`() = withHost { host ->
        fun poseAt(scale: Float): Float {
            var angle = 0f
            withClock(scale) {
                val view = pane(host)
                val motion = NativeDrawerChevronMotion(view)
                try {
                    motion.bind(expanded = false, animate = false)
                    motion.bind(expanded = true, animate = true)
                    advancePausedFrames(64)
                    angle = motion.snapshot().value
                    assertTrue(angle > 0f && angle < 180f)
                } finally {
                    motion.finish()
                    host.removeView(view)
                }
            }
            return angle
        }
        assertTrue(poseAt(0.5f) > poseAt(1f))
    }

    private fun pane(host: FrameLayout) = View(host.context).also {
        host.addView(it, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        it.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(160, View.MeasureSpec.EXACTLY))
        it.layout(0, 0, 320, 160)
    }

    private fun withHost(block: (FrameLayout) -> Unit) {
        Robolectric.buildActivity(Activity::class.java).use { controller ->
            val paused = ShadowChoreographer.isPaused()
            try {
                ShadowChoreographer.setPaused(false)
                controller.setup().visible().windowFocusChanged(true)
            } finally {
                ShadowChoreographer.setPaused(paused)
            }
            val host = FrameLayout(controller.get())
            controller.get().setContentView(host, ViewGroup.LayoutParams(320, 160))
            host.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(160, View.MeasureSpec.EXACTLY))
            host.layout(0, 0, 320, 160)
            assertTrue(host.isAttachedToWindow)
            assertEquals(320, host.width)
            block(host)
        }
    }

    private fun withClock(scale: Float, block: () -> Unit) {
        val paused = ShadowChoreographer.isPaused()
        val delay = ShadowChoreographer.getFrameDelay()
        val getter = ValueAnimator::class.java.getDeclaredMethod("getDurationScale")
        val setter = ValueAnimator::class.java.getDeclaredMethod("setDurationScale", Float::class.javaPrimitiveType!!)
        val previousScale = getter.invoke(null) as Float
        try {
            ShadowChoreographer.setPaused(true)
            ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
            setter.invoke(null, scale)
            block()
        } finally {
            try {
                setter.invoke(null, previousScale)
            } finally {
                ShadowChoreographer.setFrameDelay(delay)
                ShadowChoreographer.setPaused(paused)
            }
        }
    }
}
