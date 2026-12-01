package app.smallthings.email.compat.feature.account.server.certificate.ui

import android.app.Activity
import android.view.View
import android.widget.FrameLayout
import java.time.Duration
import kotlin.coroutines.resume
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.suspendCancellableCoroutine
import org.junit.Assert.*
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowChoreographer
import smallthingz.ui.MotionDurationScale
import smallthingz.ui.runtime.MonotonicFrameClock

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeCertificateMotionTest {
    @get:Rule val visibleWindow = RobolectricVisibleWindowRule()

    @Test fun initialDetailsAndZeroScaleSnapWithoutWaitingForFrames() = withHost { host ->
        val content = FixedView(host.activity, 120)
        val motion = CertificateDetailsMotion(host.activity, host.scope, content)
        motion.bind(true)
        host.attach(motion)
        assertEquals(120, motion.height)
        assertEquals(1f, content.alpha, 0f)
        host.scale.scaleFactor = 0f
        motion.bind(false)
        host.layout()
        assertEquals(0, motion.height)
        assertEquals(View.GONE, content.visibility)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, content.importantForAccessibility)
        motion.close()
    }

    @Test fun detailsRetainSourceEnterDelayAndEventuallyReleaseExitContent() = withHost { host ->
        val content = FixedView(host.activity, 120)
        val motion = CertificateDetailsMotion(host.activity, host.scope, content)
        host.attach(motion)
        motion.bind(true)
        host.layout()
        host.frame(0)
        host.frame(89)
        assertEquals(0f, content.alpha, 0f)
        host.frame(200)
        assertTrue(content.alpha > 0f && content.alpha < 1f)
        host.frame(1_000)
        assertEquals(1f, content.alpha, 0f)
        assertEquals(1f, content.scaleX, 0f)
        assertEquals(120, motion.height)
        motion.bind(false)
        assertEquals(View.VISIBLE, content.visibility)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, content.importantForAccessibility)
        host.layout()
        host.frame(1_001)
        host.frame(2_001)
        assertEquals(View.GONE, content.visibility)
        assertEquals(0, motion.height)
        motion.close()
    }

    @Test fun crossfadeRetiresSemanticsImmediatelyAndReversalKeepsSampledPaint() = withHost { host ->
        val advanced = FixedView(host.activity, 48).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        val accept = FixedView(host.activity, 64).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        val motion = CertificateActionsMotion(host.activity, host.scope, FixedView(host.activity, 48), advanced, accept)
        host.attach(motion)
        assertTrue(motion.bind(true))
        host.layout()
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, advanced.importantForAccessibility)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, accept.importantForAccessibility)
        assertEquals(View.VISIBLE, advanced.visibility)
        host.frame(0)
        host.frame(150)
        assertTrue(accept.alpha > 0f && accept.alpha < 1f)
        val sampled = accept.alpha
        assertTrue(motion.bind(false))
        assertEquals(sampled, accept.alpha, 0f)
        assertFalse(motion.bind(false))
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, accept.importantForAccessibility)
        host.frame(2_000)
        assertEquals(View.GONE, accept.visibility)
        assertEquals(1f, advanced.alpha, 0f)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, advanced.importantForAccessibility)
        motion.close()
    }

    @Test fun durationScaleUsesSourceTransitionAbsolutePlayTimeExactlyOnce() = withHost { host ->
        val accept = FixedView(host.activity, 48)
        val motion = CertificateActionsMotion(host.activity, host.scope, FixedView(host.activity, 48),
            FixedView(host.activity, 48), accept)
        host.attach(motion)
        motion.bind(true)
        host.layout()
        host.frame(0)
        host.frame(150)
        val at150 = accept.alpha
        host.scale.scaleFactor = 2f
        host.frame(300)
        // The cached source Transition computes (raw - start) / currentScale, not integrated deltas.
        assertEquals(at150, accept.alpha, .0001f)
        host.frame(600)
        assertEquals(1f, accept.alpha, 0f)
        motion.close()
    }

    @Test fun detachedCapturedFrameCannotReanimateSettledContent() = withHost { host ->
        val content = FixedView(host.activity, 120)
        val motion = CertificateDetailsMotion(host.activity, host.scope, content)
        host.attach(motion)
        motion.bind(true)
        host.layout()
        host.frame(0)
        host.frame(120)
        assertTrue(host.clock.hasPending)
        host.root.removeView(motion)
        assertEquals(1f, content.alpha, 0f)
        motion.close()
        host.layout()
        assertFalse(motion.isLayoutRequested)
        // The test clock deliberately delivers callbacks captured before cancellation.
        host.frame(200)
        assertEquals(1f, content.alpha, 0f)
        assertFalse(motion.isLayoutRequested)
        assertFalse(host.clock.hasPending)
    }

    private fun withHost(block: (Host) -> Unit) {
        val paused = ShadowChoreographer.isPaused()
        val delay = ShadowChoreographer.getFrameDelay()
        try {
            ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
            Robolectric.buildActivity(Activity::class.java).use { controller ->
                // Present the empty window before giving motion to the manual clock.
                ShadowChoreographer.setPaused(false)
                controller.setup().visible().windowFocusChanged(true)
                ShadowChoreographer.setPaused(true)
                val decor = controller.get().window.decorView
                assertTrue(decor.isAttachedToWindow && decor.isShown && decor.hasWindowFocus())
                assertEquals(View.VISIBLE, decor.windowVisibility)
                val host = Host(controller.get())
                try { block(host) } finally { host.scope.cancel(); host.root.removeAllViews() }
            }
        } finally {
            ShadowChoreographer.setFrameDelay(delay)
            ShadowChoreographer.setPaused(paused)
        }
    }

    private class Host(val activity: Activity) {
        val clock = ManualClock()
        val scale = TestScale()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + clock + scale)
        val root = FrameLayout(activity)
        private var motion: View? = null
        init { activity.setContentView(root) }
        fun attach(view: View) { motion = view; root.addView(view); layout() }
        fun layout() {
            motion?.let {
                it.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(1_000, View.MeasureSpec.AT_MOST))
                it.layout(0, 0, it.measuredWidth, it.measuredHeight)
            }
        }
        fun frame(milliseconds: Long) {
            clock.frame(1_000_000_000L + milliseconds * 1_000_000L)
            if (motion?.isAttachedToWindow == true) layout()
        }
    }

    private class FixedView(activity: Activity, private val naturalHeight: Int) : View(activity) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), naturalHeight)
        }
    }

    private class TestScale : MotionDurationScale { override var scaleFactor = 1f }

    private class ManualClock : MonotonicFrameClock {
        private val pending = mutableListOf<(Long) -> Unit>()
        val hasPending get() = pending.isNotEmpty()
        override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R =
            suspendCancellableCoroutine { continuation ->
                pending += { time ->
                    val value = onFrame(time)
                    if (continuation.isActive) continuation.resume(value)
                }
            }
        fun frame(time: Long) {
            val captured = pending.toList()
            pending.clear()
            captured.forEach { it(time) }
        }
    }
}
