package app.smallthings.email.feature.notification.api.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.view.animation.LinearInterpolator
import kotlin.math.roundToInt

/**
 * Restores caller-owned banner expansion, collapse and fade without retaining action authority.
 * The old host used a 300 ms size transform holding its initial height for the first quarter.
 * Platform ValueAnimator owns system duration scaling; durations are never multiplied here.
 */
internal class NativeBannerMotion(
    private val host: LinearLayout,
    private val canAnimate: () -> Boolean,
    private val clear: () -> Unit,
) {
    var isRetiring = false
        private set
    private var animator: ValueAnimator? = null
    private var pending = false
    private var startHeight = 0
    private var targetHeight = 0
    private var lastNaturalHeight = -1
    private var progress = 1f
    private var heightStartProgress = 0.25f
    private var startAlpha = 1f
    private var targetAlpha = 1f
    private var originalAccessibility = host.importantForAccessibility
    private var hidingAccessibility = false

    fun replace(hasContent: Boolean, replaceContent: () -> Unit) {
        // Cancel a retained DOWN before revoking the old content. Native button actions also have
        // the host's generation guard, including accessibility/keyboard activation.
        val now = SystemClock.uptimeMillis()
        val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
        try { host.dispatchTouchEvent(cancel) } finally { cancel.recycle() }
        val shownHeight = if (host.visibility != View.VISIBLE) 0 else
            if (pending || animator != null) currentHeight() else host.height
        stopAnimator()
        pending = false
        restoreAccessibility()
        isRetiring = !hasContent
        val animate = host.isAttachedToWindow && canAnimate() && ValueAnimator.areAnimatorsEnabled()
        if (!hasContent && (!animate || host.childCount == 0 || shownHeight == 0)) {
            finish()
            return
        }
        if (hasContent) replaceContent()
        host.visibility = View.VISIBLE
        if (!animate) {
            finish()
            return
        }
        startHeight = shownHeight
        progress = 0f
        heightStartProgress = 0.25f
        startAlpha = if (hasContent) 0f else host.alpha
        targetAlpha = if (hasContent) 1f else 0f
        host.alpha = startAlpha
        if (isRetiring) {
            originalAccessibility = host.importantForAccessibility
            hidingAccessibility = true
            host.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        pending = true
        host.requestLayout()
    }

    /** Called after normal child measurement, so wrapping, fonts and width remain authoritative. */
    fun measuredHeight(naturalHeight: Int): Int {
        val nextHeight = if (isRetiring) 0 else naturalHeight
        if (!pending && animator == null && lastNaturalHeight >= 0 &&
            nextHeight != lastNaturalHeight && !isRetiring && host.isAttachedToWindow &&
            canAnimate() && ValueAnimator.areAnimatorsEnabled()) {
            startHeight = host.height
            progress = 0f
            heightStartProgress = 0.25f
            startAlpha = 1f
            targetAlpha = 1f
            pending = true
        }
        if (animator != null && nextHeight != targetHeight) {
            // Rebase the height channel before replacing its target. A wrapping/learn-more
            // update must not multiply its new distance by already elapsed progress.
            startHeight = currentHeight()
            heightStartProgress = progress
        }
        lastNaturalHeight = nextHeight
        targetHeight = nextHeight
        if (pending) {
            pending = false
            if (!host.isAttachedToWindow || !canAnimate() || !ValueAnimator.areAnimatorsEnabled()) {
                finish()
                return nextHeight
            }
            start()
        }
        return if (animator != null) currentHeight() else nextHeight
    }

    private fun currentHeight(): Int {
        val heightProgress = if (heightStartProgress >= 1f) 1f else
            ((progress - heightStartProgress) / (1f - heightStartProgress)).coerceIn(0f, 1f)
        return (startHeight + (targetHeight - startHeight) * heightProgress).roundToInt().coerceAtLeast(0)
    }

    private fun start() {
        val next = ValueAnimator.ofFloat(0f, 1f)
        animator = next
        next.duration = 300L
        next.interpolator = LinearInterpolator()
        next.addUpdateListener {
            if (animator === next) {
                progress = it.animatedValue as Float
                host.alpha = startAlpha + (targetAlpha - startAlpha) * progress
                host.requestLayout()
            }
        }
        next.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (animator === next) finish()
            }
        })
        next.start()
    }

    private fun stopAnimator() {
        val previous = animator
        animator = null
        previous?.removeAllListeners()
        previous?.removeAllUpdateListeners()
        previous?.cancel()
    }

    private fun restoreAccessibility() {
        if (hidingAccessibility) {
            hidingAccessibility = false
            host.importantForAccessibility = originalAccessibility
        }
    }

    fun finish() {
        stopAnimator()
        pending = false
        progress = 1f
        host.alpha = 1f
        restoreAccessibility()
        if (isRetiring) {
            if (host.childCount > 0) clear()
            host.visibility = View.GONE
            lastNaturalHeight = 0
        }
        host.requestLayout()
    }
}
