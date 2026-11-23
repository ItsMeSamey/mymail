package app.smallthings.email.feature.navigation.drawer.dropdown.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.view.View
import android.view.animation.LinearInterpolator
import smallthingz.ui.animation.core.TargetBasedAnimation
import smallthingz.ui.animation.core.VectorConverter
import smallthingz.ui.animation.core.getVelocityFromNanos
import smallthingz.ui.animation.core.spring

internal data class NativeDrawerChevronPose(val value: Float, val velocity: Float = 0f)

/** AnimatedExpandIcon's native default spring, with retained value and velocity across retargets. */
internal class NativeDrawerChevronMotion(private val view: View) {
    private var driver: ValueAnimator? = null
    private var target: Float? = null
    private var velocity = 0f

    init {
        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = Unit
            override fun onViewDetachedFromWindow(view: View) = finish()
        })
    }

    fun snapshot() = NativeDrawerChevronPose(view.rotation, velocity)

    fun bind(expanded: Boolean, animate: Boolean, initial: NativeDrawerChevronPose? = null) {
        val end = if (expanded) 180f else 0f
        if (initial == null && target == end && animate) return
        val start = initial ?: snapshot()
        cancel()
        target = end
        if (!animate || !view.isAttachedToWindow || !ValueAnimator.areAnimatorsEnabled()) {
            view.rotation = end
            velocity = 0f
            return
        }
        val sample = TargetBasedAnimation(
            animationSpec = spring<Float>(),
            typeConverter = Float.VectorConverter,
            initialValue = start.value,
            targetValue = end,
            initialVelocity = start.velocity,
        )
        view.rotation = start.value
        velocity = start.velocity
        val nanos = sample.durationNanos
        val current = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = ((nanos + 999_999L) / 1_000_000L).coerceAtLeast(1L)
            interpolator = LinearInterpolator()
        }
        driver = current
        current.addUpdateListener {
            if (driver === current) {
                val time = (it.animatedFraction.toDouble() * nanos).toLong()
                view.rotation = sample.getValueFromNanos(time)
                velocity = sample.getVelocityFromNanos(time)
            }
        }
        current.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (driver === current) finish()
            }
        })
        current.start()
    }

    fun finish() {
        cancel()
        target?.let { view.rotation = it }
        velocity = 0f
    }

    private fun cancel() {
        val previous = driver
        driver = null
        previous?.removeAllUpdateListeners()
        previous?.removeAllListeners()
        previous?.cancel()
    }
}
