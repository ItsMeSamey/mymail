package app.smallthings.email.feature.navigation.drawer.dropdown.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.FrameLayout

/** Original drawer account-selector vertical transition, owned by the native content host. */
internal class NativeDrawerContentMotion(private val host: FrameLayout) {
    private var animator: ValueAnimator? = null
    private var outgoing: View? = null
    private var incoming: View? = null

    fun start(old: View, next: View, opening: Boolean, animate: Boolean, startOffset: Float = old.translationY) {
        finish()
        outgoing = old
        incoming = next
        if (!animate || !host.isAttachedToWindow || !host.isShown || host.height <= 0 ||
            !ValueAnimator.areAnimatorsEnabled()) {
            finish()
            return
        }
        // Upstream DrawerContent: opening enters from -height and exits to +height;
        // closing reverses both. This vertical motion is independent of layout direction.
        val distance = host.height.toFloat() * if (opening) 1f else -1f
        // On reversal, replace the older inert scene at its existing position and keep the
        // current scene at its presented offset. Retiring callbacks never reset a newer pose.
        val nextStart = startOffset - distance
        old.translationY = startOffset
        next.translationY = nextStart
        val motion = ValueAnimator.ofFloat(0f, 1f)
        animator = motion
        motion.duration = 300L
        motion.interpolator = PathInterpolator(0.4f, 0f, 0.2f, 1f)
        motion.addUpdateListener {
            if (animator === motion) {
                val progress = it.animatedValue as Float
                old.translationY = startOffset + (distance - startOffset) * progress
                next.translationY = nextStart * (1f - progress)
            }
        }
        motion.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (animator === motion) finish()
            }
        })
        // ValueAnimator applies the platform duration scale once, including a runtime switch to0.
        motion.start()
    }

    fun finish() {
        val previous = animator
        animator = null
        previous?.removeAllUpdateListeners()
        previous?.removeAllListeners()
        previous?.cancel()
        incoming?.translationY = 0f
        val old = outgoing
        outgoing = null
        incoming = null
        old?.translationY = 0f
        if (old?.parent === host) host.removeView(old)
    }
}
