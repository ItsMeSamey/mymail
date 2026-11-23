package app.smallthings.email.feature.navigation.drawer.dropdown.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import smallthingz.ui.animation.core.Spring
import smallthingz.ui.animation.core.TargetBasedAnimation
import smallthingz.ui.animation.core.VectorConverter
import smallthingz.ui.animation.core.getVelocityFromNanos
import smallthingz.ui.animation.core.spring

internal data class NativeDrawerHeaderPose(
    val offset: Float,
    val alpha: Float,
    val offsetVelocity: Float = 0f,
    val alphaVelocity: Float = 0f,
)

/** Account-id transition from AccountView: physical right entry, left exit, with spring fade. */
internal class NativeDrawerHeaderMotion(private val host: FrameLayout) {
    private class Session(val old: View, val next: View, val driver: ValueAnimator) {
        var oldPose = NativeDrawerHeaderPose(old.translationX, old.alpha)
        var nextPose = NativeDrawerHeaderPose(next.translationX, next.alpha)
    }

    private var session: Session? = null

    init {
        host.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = Unit
            override fun onViewDetachedFromWindow(view: View) = finish()
        })
    }

    fun capture(view: View): NativeDrawerHeaderPose {
        val active = session
        val sampled = if (active == null) null else when (view) {
            active.old -> active.oldPose
            active.next -> active.nextPose
            else -> null
        }
        return NativeDrawerHeaderPose(
            offset = view.translationX,
            alpha = view.alpha,
            offsetVelocity = sampled?.offsetVelocity ?: 0f,
            alphaVelocity = sampled?.alphaVelocity ?: 0f,
        )
    }

    /** Both panes belong to host. The caller retires old input before invoking this. */
    fun start(old: View, next: View, startPose: NativeDrawerHeaderPose, animate: Boolean) {
        finish()
        if (!animate || !host.isAttachedToWindow || host.width <= 0 || !ValueAnimator.areAnimatorsEnabled()) {
            host.removeView(old)
            next.translationX = 0f
            next.alpha = 1f
            return
        }

        val width = host.width.toFloat()
        fun channel(start: Float, end: Float, velocity: Float, threshold: Float) = TargetBasedAnimation(
            animationSpec = spring<Float>(stiffness = Spring.StiffnessMediumLow, visibilityThreshold = threshold),
            typeConverter = Float.VectorConverter,
            initialValue = start,
            targetValue = end,
            initialVelocity = velocity,
        )
        val oldX = channel(startPose.offset, -width, startPose.offsetVelocity, 1f)
        val oldAlpha = channel(startPose.alpha, 0f, startPose.alphaVelocity, 0.01f)
        val nextX = channel(width, 0f, 0f, 1f)
        val nextAlpha = channel(0f, 1f, 0f, 0.01f)
        val nanos = maxOf(oldX.durationNanos, oldAlpha.durationNanos, nextX.durationNanos, nextAlpha.durationNanos)
        val driver = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = ((nanos + 999_999L) / 1_000_000L).coerceAtLeast(1L)
            interpolator = LinearInterpolator()
        }
        val active = Session(old, next, driver)
        session = active
        fun present(time: Long) {
            active.oldPose = NativeDrawerHeaderPose(
                oldX.getValueFromNanos(time), oldAlpha.getValueFromNanos(time),
                oldX.getVelocityFromNanos(time), oldAlpha.getVelocityFromNanos(time),
            )
            active.nextPose = NativeDrawerHeaderPose(
                nextX.getValueFromNanos(time), nextAlpha.getValueFromNanos(time),
                nextX.getVelocityFromNanos(time), nextAlpha.getVelocityFromNanos(time),
            )
            old.translationX = active.oldPose.offset
            old.alpha = active.oldPose.alpha.coerceIn(0f, 1f)
            next.translationX = active.nextPose.offset
            next.alpha = active.nextPose.alpha.coerceIn(0f, 1f)
        }
        present(0L)
        driver.addUpdateListener {
            if (session === active) present((it.animatedFraction.toDouble() * nanos).toLong())
        }
        driver.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (session === active) finish()
            }
        })
        // Native samplers determine the curve; this platform driver applies the system scale once.
        driver.start()
    }

    fun finish() {
        val active = session ?: return
        session = null
        active.driver.removeAllUpdateListeners()
        active.driver.removeAllListeners()
        active.driver.cancel()
        active.next.translationX = 0f
        active.next.alpha = 1f
        host.removeView(active.old)
    }
}
