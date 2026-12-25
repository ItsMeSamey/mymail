package app.smallthings.email.feature.notification.api.ui

import android.app.Activity
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import org.junit.Assert.*
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import app.smallthings.email.core.android.testing.advancePausedFrames
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeBannerMotionTest {
    @get:Rule val visibleWindow = RobolectricVisibleWindowRule()

    @Test fun `entry expands and fade settles with natural height`() = withHost(1f) { host ->
        host.replace(true)
        host.measureAndLayout()
        assertEquals(0, host.height)
        assertEquals(0f, host.alpha, 0f)
        advance(host)
        assertEquals(100, host.height)
        assertEquals(1f, host.alpha, 0f)
        assertEquals(View.VISIBLE, host.visibility)
    }

    @Test fun `zero duration scale immediately applies entrance and removal`() = withHost(0f) { host ->
        host.replace(true)
        host.measureAndLayout()
        assertEquals(100, host.height)
        assertEquals(1f, host.alpha, 0f)
        host.replace(false)
        assertEquals(0, host.childCount)
        assertEquals(View.GONE, host.visibility)
        assertEquals(1, host.clears)
    }

    @Test fun `exit revokes interaction and accessibility before visual removal`() = withHost(0.5f) { host ->
        host.replace(true); advance(host)
        val originalAccessibility = host.importantForAccessibility
        host.replace(false)
        host.measureAndLayout()
        assertTrue(host.motion.isRetiring)
        assertEquals(1, host.childCount)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, host.importantForAccessibility)
        assertEquals(0, host.clears)
        advance(host)
        assertEquals(View.GONE, host.visibility)
        assertEquals(0, host.childCount)
        assertEquals(1, host.clears)
        assertEquals(originalAccessibility, host.importantForAccessibility)
    }

    @Test fun `replacement during exit cannot clear the new content`() = withHost(1f) { host ->
        host.replace(true); advance(host)
        host.replace(false); host.measureAndLayout()
        advancePausedFrames(80)
        host.replace(true)
        val replacement = host.getChildAt(0)
        advance(host)
        assertSame(replacement, host.getChildAt(0))
        assertEquals(0, host.clears)
        assertFalse(host.motion.isRetiring)
        assertEquals(View.VISIBLE, host.visibility)
        assertEquals(1f, host.alpha, 0f)
    }

    @Test fun `lifecycle settlement releases retiring content and prevents stale frames`() = withHost(1f) { host ->
        host.replace(true); advance(host)
        host.replace(false); host.measureAndLayout()
        host.motion.finish()
        assertEquals(1, host.clears)
        assertEquals(View.GONE, host.visibility)
        advancePausedFrames(1000)
        assertEquals(1, host.clears)
        assertEquals(1f, host.alpha, 0f)
        // GONE retains old Android bounds; a later banner must still expand from zero.
        host.replace(true)
        host.measureAndLayout()
        assertEquals(0, host.height)
        advance(host)
        assertEquals(100, host.height)
    }

    @Test fun `changed content height animates without replacing the active card`() = withHost(1f) { host ->
        host.replace(true); advance(host)
        val card = host.getChildAt(0)
        host.contentHeight = 160
        host.measureAndLayout()
        assertEquals(100, host.height)
        advance(host)
        assertEquals(160, host.height)
        assertSame(card, host.getChildAt(0))
        assertEquals(1f, host.alpha, 0f)
    }

    @Test fun `disabled lifecycle admission settles without waiting for frames`() = withHost(1f) { host ->
        host.admitted = false
        host.replace(true); host.measureAndLayout()
        assertEquals(100, host.height)
        assertEquals(1f, host.alpha, 0f)
        host.replace(false)
        assertEquals(View.GONE, host.visibility)
        assertEquals(1, host.clears)
    }

    @Test fun `midflight natural height changes retain current height and opacity`() = withHost(1f) { host ->
        host.replace(true)
        host.measureAndLayout()
        advancePausedFrames(160)
        host.measureAndLayout()
        val beforeHeight = host.height
        val beforeAlpha = host.alpha
        assertTrue(beforeHeight in 1..99)
        val beforeMeasures = host.measureCount
        host.contentHeight = 180
        host.measureAndLayout()
        assertTrue(host.measureCount > beforeMeasures)
        assertEquals(beforeHeight, host.height)
        assertEquals(beforeAlpha, host.alpha, 0f)
        advance(host)
        assertEquals(180, host.height)
        assertEquals(1f, host.alpha, 0f)
    }

    private fun advance(host: TestHost) {
        host.measureAndLayout()
        advancePausedFrames(1000)
        host.measureAndLayout()
    }

    private fun withHost(scale: Float, block: (TestHost) -> Unit) {
        val type = android.animation.ValueAnimator::class.java
        val original = type.getDeclaredMethod("getDurationScale").invoke(null) as Float
        val setter = type.getDeclaredMethod("setDurationScale", java.lang.Float.TYPE)
        val framePaused = ShadowChoreographer.isPaused()
        val frameDelay = ShadowChoreographer.getFrameDelay()
        try {
            // PAUSED Looper alone leaves vsync auto-advancing the virtual clock during layout.
            // Advance frames only through the explicit idleFor budgets used by each assertion.
            ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
            setter.invoke(null, scale)
            Robolectric.buildActivity(Activity::class.java).use { controller ->
                ShadowChoreographer.setPaused(false)
                controller.setup().visible().windowFocusChanged(true)
                ShadowChoreographer.setPaused(true)
                val host = TestHost(controller.get())
                controller.get().setContentView(host)
                try { block(host) } finally { host.motion.finish() }
            }
        } finally {
            try { setter.invoke(null, original) } finally {
                ShadowChoreographer.setFrameDelay(frameDelay)
                ShadowChoreographer.setPaused(framePaused)
            }
        }
    }

    private class TestHost(activity: Activity) : LinearLayout(activity) {
        var admitted = true
        var clears = 0
        var contentHeight = 100
            set(value) {
                field = value
                if (childCount > 0) getChildAt(0).layoutParams = getChildAt(0).layoutParams.apply { height = value }
                requestLayout()
            }
        var measureCount = 0
            private set
        val motion = NativeBannerMotion(this, { admitted }) { clears++; removeAllViews() }
        init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES }
        fun replace(present: Boolean) = motion.replace(present) {
            removeAllViews()
            addView(View(context), LayoutParams(320, contentHeight))
        }
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            measureCount++
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            setMeasuredDimension(320, motion.measuredHeight(if (childCount > 0) contentHeight else 0))
        }
        override fun dispatchTouchEvent(event: MotionEvent): Boolean =
            if (motion.isRetiring) true else super.dispatchTouchEvent(event)
        fun measureAndLayout() {
            val before = android.os.SystemClock.uptimeMillis()
            measure(MeasureSpec.makeMeasureSpec(320, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(500, MeasureSpec.AT_MOST))
            layout(0, 0, measuredWidth, measuredHeight)
            assertEquals("Measurement must not consume the test's animation budget",
                before, android.os.SystemClock.uptimeMillis())
        }
    }
}
