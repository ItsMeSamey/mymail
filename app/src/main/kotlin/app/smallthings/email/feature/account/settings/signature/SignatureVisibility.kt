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
import app.smallthings.email.compat.feature.account.common.ui.AccountFrameClock
import app.smallthings.email.compat.feature.account.common.ui.AccountFrames
import app.smallthings.email.compat.feature.account.common.ui.AccountStatusMotion
import app.smallthings.email.compat.feature.account.common.ui.AndroidAccountFrameClock
import kotlin.math.roundToInt

/**
 * Retains signature editors while source fade/slide visibility transitions finish.
 * Both channels sample the same scaled frame clock so reversing a transition retains its pose.
 */
internal class SignatureVisibility(
    context: Context,
    private val slides: Boolean = false,
    durationScale: (() -> Float)? = null,
) : FrameLayout(context), AutoCloseable {
    private val opacity = AccountStatusMotion.Scalar(0f)
    private val offset = AccountStatusMotion.Scalar(0f)
    private var previousFrame: Long? = null
    private var playTime = 0.0
    private val clock = AndroidAccountFrameClock(context)
    private val frames = AccountFrames(object : AccountFrameClock by clock {
        override val durationScale get() = durationScale?.invoke() ?: clock.durationScale
    }, { opacity.running || offset.running }, ::sample)

    private var owner: LifecycleOwner? = null
    private var initialized = false
    private var targetVisible = false
    private var closed = false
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
        if (first || !active || frames.durationScale == 0f) {
            settle()
            return
        }
        val enteringFromGone = slides && next && visibility == GONE
        if (next) visibility = VISIBLE
        if (enteringFromGone) {
            awaitingLayout = true
            opacity.snap(0f)
            alpha = 0f
            requestLayout()
            return
        }
        animateTarget()
    }

    private fun animateTarget() {
        awaitingLayout = false
        opacity.target(if (targetVisible) 1f else 0f, playTime.toLong())
        if (slides) offset.target(if (targetVisible) 0f else hiddenOffset(), playTime.toLong())
        publish()
        frames.request()
    }

    private fun sample(time: Long, scale: Float) {
        previousFrame?.let { previous ->
            if (scale > 0f) playTime += (time - previous).coerceAtLeast(0L).toDouble() / scale
        }
        opacity.frame(playTime.toLong(), scale == 0f)
        offset.frame(playTime.toLong(), scale == 0f)
        previousFrame = if (opacity.running || offset.running) time else null
        publish()
    }

    private fun hiddenOffset() = -(height / 2).toFloat()

    private fun publish() {
        if (closed) return
        alpha = opacity.value.coerceIn(0f, 1f)
        getChildAt(0)?.translationY = if (slides) offset.value.roundToInt().toFloat() else 0f
        if (!targetVisible && !opacity.running && !offset.running) {
            visibility = GONE
            alpha = 1f
            getChildAt(0)?.translationY = 0f
        }
    }

    private fun settle() {
        awaitingLayout = false
        frames.cancel()
        previousFrame = null
        opacity.snap(if (targetVisible) 1f else 0f)
        offset.snap(if (targetVisible || !slides) 0f else hiddenOffset())
        visibility = if (targetVisible && !closed) VISIBLE else GONE
        alpha = 1f
        getChildAt(0)?.translationY = 0f
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (slides && !targetVisible) {
            if (opacity.running || offset.running) offset.target(hiddenOffset(), playTime.toLong())
            else offset.snap(hiddenOffset())
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (awaitingLayout && targetVisible) {
            offset.snap(hiddenOffset())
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
