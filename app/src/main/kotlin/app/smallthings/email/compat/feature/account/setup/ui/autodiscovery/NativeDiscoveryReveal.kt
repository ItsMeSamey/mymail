package app.smallthings.email.compat.feature.account.setup.ui.autodiscovery

import kotlin.math.roundToInt
import android.content.Context
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import org.smallthingz.ui.MaterialActionButton

/** Clips the retained detail row while its disclosure animates. */
internal class NativeDiscoveryReveal(
    context: Context,
    private val owner: LifecycleOwner,
    initiallyVisible: Boolean,
    private val retainedView: View,
    bottomInsetPx: Int = 0,
) : FrameLayout(context), AutoCloseable {
    private var requestedVisible = initiallyVisible
    private var attached = false
    private var closed = false
    private var admitted = false
    private var progress = if (initiallyVisible) 1f else 0f
    private var animator: android.animation.ValueAnimator? = null
    private val retained = FrameLayout(context).apply {
        setPadding(0, 0, 0, bottomInsetPx)
        addView(retainedView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        alpha = progress
    }

    private fun settle() {
        animator?.cancel()
        animator = null
        present(if (requestedVisible) 1f else 0f)
    }

    private fun present(fraction: Float) {
        progress = fraction
        retained.alpha = fraction
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        setMeasuredDimension(measuredWidth, (measuredHeight * progress).roundToInt())
    }

    private val lifecycleObserver = LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_DESTROY) close() else bindAdmission()
    }

    val acceptsNativeInput: Boolean
        get() = !closed && requestedVisible && attached && isShown &&
            owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

    init {
        clipChildren = true
        clipToPadding = true
        addView(retained, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        bindAdmission()
        owner.lifecycle.addObserver(lifecycleObserver)
    }

    fun visible(value: Boolean) {
        if (closed || requestedVisible == value) return
        requestedVisible = value
        // Revoke authority before the outgoing pixels begin their exit.
        bindAdmission()
        animator?.cancel()
        if (attached && isLaidOut && owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
            android.animation.ValueAnimator.areAnimatorsEnabled()
        ) {
            val target = if (value) 1f else 0f
            animator = android.animation.ValueAnimator.ofFloat(progress, target).apply {
                duration = (220 * kotlin.math.abs(target - progress)).roundToInt().toLong()
                addUpdateListener { present(it.animatedValue as Float) }
                start()
            }
        } else settle()
    }

    private fun bindAdmission() {
        val next = acceptsNativeInput
        if (admitted && !next) {
            retained.cancelPendingInputEvents()
            cancelNativeInput(retainedView)
            retained.clearFocus()
        }
        admitted = next
        importantForAccessibility = if (next) IMPORTANT_FOR_ACCESSIBILITY_NO
            else IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        retained.importantForAccessibility = importantForAccessibility
        retained.descendantFocusability = if (next) FOCUS_AFTER_DESCENDANTS else FOCUS_BLOCK_DESCENDANTS
        if (closed || !attached || !owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) settle()
    }

    private fun cancelNativeInput(view: View) {
        (view as? MaterialActionButton)?.cancelInput()
        if (view is ViewGroup) for (index in 0 until view.childCount) cancelNativeInput(view.getChildAt(index))
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean =
        acceptsNativeInput && super.dispatchTouchEvent(event)

    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        acceptsNativeInput && super.dispatchKeyEvent(event)

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        attached = true
        bindAdmission()
    }

    override fun onDetachedFromWindow() {
        attached = false
        bindAdmission()
        super.onDetachedFromWindow()
    }

    override fun close() {
        if (closed) return
        closed = true
        bindAdmission()
        owner.lifecycle.removeObserver(lifecycleObserver)
        closeControls(retainedView)
    }

    private fun closeControls(view: View) {
        if (view is ViewGroup) for (index in 0 until view.childCount) closeControls(view.getChildAt(index))
        (view as? AutoCloseable)?.close()
    }
}
