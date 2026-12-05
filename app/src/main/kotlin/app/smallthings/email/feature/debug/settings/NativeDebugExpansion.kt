package app.smallthings.email.feature.debug.settings

import android.content.Context
import android.graphics.Rect
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import kotlin.math.roundToInt

/**
 * The native expansion owns only presentation. The screen retains editors and controls
 * across a completed exit, and closes their logical owners when the route is destroyed.
 */
internal class NativeDebugExpansion(
    context: Context,
    initiallyVisible: Boolean,
    private val retainedContent: View,
    private val inputAllowed: () -> Boolean,
) : FrameLayout(context), AutoCloseable {
    private var closed = false
    private val contentAccessibility = retainedContent.importantForAccessibility
    var targetVisible: Boolean = initiallyVisible
        private set

    val acceptsNativeInput: Boolean
        get() = !closed && targetVisible && isAttachedToWindow && isShown && inputAllowed()

    private var started = false
    private var progress = if (initiallyVisible) 1f else 0f
    private var animation: ValueAnimator? = null

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        settle()
        publishAccessibility()
    }

    fun setStarted(value: Boolean) {
        if (started == value) return
        started = value
        if (!value) settle()
    }

    fun bindVisible(visible: Boolean) {
        if (closed || targetVisible == visible) return
        targetVisible = visible
        publishAccessibility()
        if (!visible) cancelInputAndFocus()
        stopAnimation()
        if (!started || !isAttachedToWindow || !ValueAnimator.areAnimatorsEnabled()) {
            settle()
            return
        }
        if (visible && retainedContent.parent == null) addView(retainedContent, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        visibility = VISIBLE
        val end = if (visible) 1f else 0f
        animation = ValueAnimator.ofFloat(progress, end).also { animator ->
            animator.duration = (200 * kotlin.math.abs(end - progress)).toLong()
            animator.addUpdateListener {
                progress = it.animatedValue as Float
                requestLayout()
            }
            animator.addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) = settle()
            })
            animator.start()
        }
    }

    private fun stopAnimation() {
        animation?.let {
            it.removeAllListeners()
            it.removeAllUpdateListeners()
            it.cancel()
        }
        animation = null
    }

    private fun settle() {
        stopAnimation()
        progress = if (targetVisible) 1f else 0f
        if (targetVisible && retainedContent.parent == null) addView(retainedContent, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        if (!targetVisible && retainedContent.parent === this) removeView(retainedContent)
        visibility = if (targetVisible) VISIBLE else GONE
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        setMeasuredDimension(measuredWidth, (measuredHeight * progress).roundToInt())
    }

    private fun publishAccessibility() {
        retainedContent.importantForAccessibility =
            if (targetVisible && !closed) contentAccessibility else IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    private fun cancelInputAndFocus() {
        val now = SystemClock.uptimeMillis()
        val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
        try {
            super.dispatchTouchEvent(cancel)
        } finally {
            cancel.recycle()
        }
        retainedContent.findFocus()?.let { focused ->
            val token = focused.windowToken
            focused.clearFocus()
            if (token != null) {
                context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(token, 0)
            }
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean =
        acceptsNativeInput && super.dispatchTouchEvent(event)

    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        acceptsNativeInput && super.dispatchKeyEvent(event)

    override fun onRequestFocusInDescendants(direction: Int, previouslyFocusedRect: Rect?): Boolean =
        acceptsNativeInput && super.onRequestFocusInDescendants(direction, previouslyFocusedRect)

    override fun close() {
        if (closed) return
        closed = true
        targetVisible = false
        publishAccessibility()
        cancelInputAndFocus()
        settle()
    }
}
