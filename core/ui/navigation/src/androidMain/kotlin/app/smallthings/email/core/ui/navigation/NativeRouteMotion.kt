package app.smallthings.email.core.ui.navigation

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.view.View
import android.view.animation.PathInterpolator

/**
 * Short directional entrance for the new active route. Outgoing content retires immediately:
 * motion never keeps an old form, its focus, or its actions alive.
 *
 * Reverb's NativeMainPanelMotion uses a 220 ms standard tween. This smaller route entrance uses
 * that timing/curve with a 32 dp travel, rather than moving the entire mail/form screen.
 * ValueAnimator applies the system duration scale; do not multiply the duration a second time.
 */
internal class NativeRouteMotion {
    private var animator: ValueAnimator? = null
    private var target: View? = null
    private var originalAlpha = 1f
    private var originalTranslation = 0f

    fun enter(view: View, forward: Boolean, layoutDirection: Int) {
        finish()
        if (!view.isAttachedToWindow || !ValueAnimator.areAnimatorsEnabled()) return
        target = view
        originalAlpha = view.alpha
        originalTranslation = view.translationX
        val direction = (if (forward) 1f else -1f) *
            (if (layoutDirection == View.LAYOUT_DIRECTION_RTL) -1f else 1f)
        val distance = 32f * view.resources.displayMetrics.density * direction
        view.alpha = 0f
        view.translationX = originalTranslation + distance
        val next = ValueAnimator.ofFloat(0f, 1f)
        animator = next
        next.duration = 220L
        next.interpolator = PathInterpolator(0.4f, 0f, 0.2f, 1f)
        next.addUpdateListener {
            if (animator === next) {
                val progress = it.animatedValue as Float
                view.alpha = originalAlpha * progress
                view.translationX = originalTranslation + distance * (1f - progress)
            }
        }
        next.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (animator === next) finish()
            }
        })
        next.start()
    }

    fun finish() {
        val previous = animator
        animator = null
        previous?.removeAllUpdateListeners()
        previous?.removeAllListeners()
        previous?.cancel()
        target?.let {
            it.alpha = originalAlpha
            it.translationX = originalTranslation
        }
        target = null
    }
}
