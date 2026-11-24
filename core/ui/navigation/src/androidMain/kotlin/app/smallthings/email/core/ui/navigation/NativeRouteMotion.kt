package app.smallthings.email.core.ui.navigation

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.view.View
import android.view.animation.PathInterpolator
import androidx.core.view.OneShotPreDrawListener

/**
 * Short directional entrance for the new active route. Outgoing content retires immediately:
 * motion never keeps an old form, its focus, or its actions alive.
 *
 * Reverb's NativeMainPanelMotion uses a 220 ms standard tween. This smaller route entrance uses
 * that timing/curve with a 32 dp travel, rather than moving the entire mail/form screen.
 * ValueAnimator applies the system duration scale; do not multiply the duration a second time.
 */
public class NativeRouteMotion {
    private var firstDraw: OneShotPreDrawListener? = null
    private var animator: ValueAnimator? = null
    private var target: View? = null
    private var originalAlpha = 1f
    private var originalTranslation = 0f
    private val targetAttachment = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) = Unit
        override fun onViewDetachedFromWindow(view: View) {
            if (target === view) finish()
        }
    }

    public fun enter(view: View, forward: Boolean, layoutDirection: Int) {
        enter(view, forward, layoutDirection, travelDp = 32f, durationMs = 220L)
    }

    /** A mailbox already supplies context for the selected message. Keep its reveal brief. */
    public fun enterReader(view: View, layoutDirection: Int) {
        enter(view, forward = true, layoutDirection = layoutDirection, travelDp = 12f, durationMs = 120L)
    }

    private fun enter(view: View, forward: Boolean, layoutDirection: Int, travelDp: Float, durationMs: Long) {
        finish()
        if (!view.isAttachedToWindow || !ValueAnimator.areAnimatorsEnabled()) return
        target = view
        view.addOnAttachStateChangeListener(targetAttachment)
        originalAlpha = view.alpha
        originalTranslation = view.translationX
        val direction = (if (forward) 1f else -1f) *
            (if (layoutDirection == View.LAYOUT_DIRECTION_RTL) -1f else 1f)
        val distance = travelDp * view.resources.displayMetrics.density * direction
        view.alpha = 0f
        view.translationX = originalTranslation + distance
        val next = ValueAnimator.ofFloat(0f, 1f)
        animator = next
        next.duration = durationMs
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
        // A newly attached route can build its pager or inflate its form during this layout.
        // Start the clock when the incoming content has its first drawable bounds.
        firstDraw = OneShotPreDrawListener.add(view) {
            firstDraw = null
            if (animator === next) next.start()
        }
        view.invalidate()
    }

    public fun finish() {
        firstDraw?.removeListener()
        firstDraw = null
        val previous = animator
        animator = null
        previous?.removeAllUpdateListeners()
        previous?.removeAllListeners()
        previous?.cancel()
        target?.let {
            it.removeOnAttachStateChangeListener(targetAttachment)
            it.alpha = originalAlpha
            it.translationX = originalTranslation
        }
        target = null
    }
}
