package app.smallthings.email.legacy.activity.setup.signature

import android.content.Context
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.findViewTreeLifecycleOwner
import smallthingz.ui.animation.SpringValue
import smallthingz.ui.animation.core.Spring
import smallthingz.ui.animation.core.SpringSpec
import smallthingz.ui.animation.view.ViewSpringDriver
import kotlin.math.roundToInt

/**
 * Retains signature editors while source fade/slide visibility transitions finish.
 * Native spring drivers own sampling and the system duration scale, once per channel.
 */
internal class SignatureVisibility(
    context: Context,
    private val slides: Boolean = false,
    private val durationScale: () -> Float = { smallthingz.ui.interaction.view.readCachedAnimatorDurationScale(context) },
) : FrameLayout(context), AutoCloseable {
    private val opacity = SpringValue.float(0f, SpringSpec(stiffness = Spring.StiffnessMediumLow))
    private val offset = SpringValue.float(0f, SpringSpec(stiffness = Spring.StiffnessMediumLow, visibilityThreshold = 1f))
    private var fadeDriver: ViewSpringDriver<Float, smallthingz.ui.animation.core.AnimationVector1D>? = null
    private var slideDriver: ViewSpringDriver<Float, smallthingz.ui.animation.core.AnimationVector1D>? = null
    private var owner: LifecycleOwner? = null
    private var initialized = false
    private var targetVisible = false
    private var closed = false
    private var changing = false
    private var awaitingLayout = false
    private var activeKey: KeyEvent? = null
    private val lifecycleObserver = LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_STOP || event == Lifecycle.Event.ON_DESTROY) {
            cancelGestures()
            cancelInput(this)
            settle()
        }
    }

    val admitsInput: Boolean
        get() = !closed && targetVisible && isAttachedToWindow && isShown &&
            windowVisibility == VISIBLE && owner?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) != false

    init {
        visibility = GONE
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        descendantFocusability = FOCUS_BLOCK_DESCENDANTS
        clipChildren = false
        clipToPadding = false
    }

    fun show(next: Boolean) {
        if (closed || initialized && next == targetVisible) return
        val first = !initialized
        initialized = true
        targetVisible = next
        importantForAccessibility = if (next) IMPORTANT_FOR_ACCESSIBILITY_AUTO else IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        descendantFocusability = if (next) FOCUS_BEFORE_DESCENDANTS else FOCUS_BLOCK_DESCENDANTS
        if (!next) {
            cancelGestures()
            cancelInput(this)
            findFocus()?.clearFocus()
        }
        val active = isAttachedToWindow && windowVisibility == VISIBLE &&
            (parent as? View)?.isShown != false &&
            owner?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) != false
        if (first || !active || durationScale() == 0f) {
            settle()
            return
        }
        val enteringFromGone = slides && next && visibility == GONE
        if (next) visibility = VISIBLE
        if (enteringFromGone) {
            awaitingLayout = true
            opacity.snapTo(0f)
            alpha = 0f
            requestLayout()
            return
        }
        animateTarget()
    }

    private fun animateTarget() {
        awaitingLayout = false
        if (fadeDriver == null) fadeDriver = ViewSpringDriver(this, opacity, { publish() }, durationScale)
        if (slides && slideDriver == null) slideDriver = ViewSpringDriver(this, offset, { publish() }, durationScale)
        changing = true
        try {
            fadeDriver?.retarget(if (targetVisible) 1f else 0f)
            slideDriver?.retarget(if (targetVisible || !slides) 0f else hiddenOffset())
        } finally {
            changing = false
        }
        publish()
    }

    private fun hiddenOffset() = -(height / 2).toFloat()

    private fun publish() {
        if (changing || closed) return
        alpha = opacity.value.coerceIn(0f, 1f)
        getChildAt(0)?.translationY = if (slides) offset.value.roundToInt().toFloat() else 0f
        if (!targetVisible && !opacity.isRunning && !offset.isRunning) {
            visibility = GONE
            alpha = 1f
            getChildAt(0)?.translationY = 0f
        }
    }

    private fun settle() {
        awaitingLayout = false
        fadeDriver?.close()
        slideDriver?.close()
        fadeDriver = null
        slideDriver = null
        opacity.snapTo(if (targetVisible) 1f else 0f)
        offset.snapTo(if (targetVisible || !slides) 0f else hiddenOffset())
        visibility = if (targetVisible && !closed) VISIBLE else GONE
        alpha = 1f
        getChildAt(0)?.translationY = 0f
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (slides && !targetVisible) {
            if (opacity.isRunning || offset.isRunning) slideDriver?.retarget(hiddenOffset())
            else offset.snapTo(hiddenOffset())
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (awaitingLayout && targetVisible) {
            offset.snapTo(hiddenOffset())
            animateTarget()
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean =
        if (admitsInput) super.dispatchTouchEvent(event) else true

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (!admitsInput) return true
        if (event.action == KeyEvent.ACTION_DOWN) activeKey = KeyEvent(event)
        val handled = super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_UP) activeKey = null
        return handled
    }

    private fun cancelGestures() {
        val now = SystemClock.uptimeMillis()
        val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
        try { super.dispatchTouchEvent(cancel) } finally { cancel.recycle() }
        activeKey?.let { key ->
            super.dispatchKeyEvent(KeyEvent.changeFlags(
                KeyEvent.changeAction(key, KeyEvent.ACTION_UP), key.flags or KeyEvent.FLAG_CANCELED,
            ))
        }
        activeKey = null
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        owner = findViewTreeLifecycleOwner()
        owner?.lifecycle?.addObserver(lifecycleObserver)
    }

    override fun onDetachedFromWindow() {
        cancelGestures()
        cancelInput(this)
        settle()
        owner?.lifecycle?.removeObserver(lifecycleObserver)
        owner = null
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        // Framework may call this before Kotlin field initialization finishes.
        if (initialized && visibility != VISIBLE) {
            cancelGestures()
            cancelInput(this)
            settle()
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        targetVisible = false
        cancelGestures()
        cancelInput(this)
        findFocus()?.clearFocus()
        owner?.lifecycle?.removeObserver(lifecycleObserver)
        owner = null
        settle()
    }

    private fun cancelInput(view: View) {
        view.cancelPendingInputEvents()
        if (view is android.view.ViewGroup) {
            for (index in 0 until view.childCount) cancelInput(view.getChildAt(index))
        }
    }
}
