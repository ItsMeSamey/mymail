package app.smallthings.email.compat.feature.onboarding.permissions.ui

import android.content.Context
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.findViewTreeLifecycleOwner
import smallthingz.ui.animation.TransitionValue
import smallthingz.ui.animation.core.AnimationVector1D
import smallthingz.ui.animation.core.FastOutSlowInEasing
import smallthingz.ui.animation.core.SpringSpec
import smallthingz.ui.animation.core.TweenSpec
import smallthingz.ui.animation.core.VectorConverter
import smallthingz.ui.animation.view.ViewFrameLoop
import smallthingz.ui.components.NativeModalWindowRuntime
import smallthingz.ui.interaction.view.isNativeClickActivationKey
import kotlin.math.roundToLong

/** Retains both native footer controls; only the current action owns input during a crossfade. */
internal class NativePermissionActions(context: Context, next: View, skip: View) :
    FrameLayout(context), AutoCloseable {
    private val nextGate = ActionGate(context, next)
    private val skipGate = ActionGate(context, skip)
    private val motion = PermissionActionMotion()
    private val runtime = NativeModalWindowRuntime(context)
    private val frames = ViewFrameLoop(this, runtime.scope, { motion.running }) { time, scale ->
        if (canAnimateTransition()) {
            motion.frame(time, scale)
            publish()
        } else settle()
    }
    private var owner: LifecycleOwner? = null
    private var closed = false
    private var ready = false
    private var attached = false
    private var restoreActionFocus = false
    private val observer = object : DefaultLifecycleObserver {
        override fun onStart(owner: LifecycleOwner) = updateAdmission()
        override fun onStop(owner: LifecycleOwner) = updateAdmission()
        override fun onDestroy(owner: LifecycleOwner) = updateAdmission()
    }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        addView(nextGate, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        addView(skipGate, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        ready = true
        publish()
    }

    fun showNext(value: Boolean) {
        if (closed) return
        val hadFocus = nextGate.hasFocus() || skipGate.hasFocus()
        val changed = motion.target != value
        motion.target(value, canAnimateTransition() && frames.durationScale > 0f)
        updateAdmission()
        publish()
        if (changed && hadFocus) activeGate()?.requestActionFocus()
        frames.request()
    }

    /** Also guards programmatic/virtual-accessibility clicks that bypass ancestor dispatch. */
    fun canActivate(next: Boolean): Boolean =
        !closed && motion.target == next && canAnimateTransition()

    private fun canAnimateTransition(): Boolean = !closed && attached && isAttachedToWindow && isShown &&
        windowVisibility == VISIBLE &&
        (owner?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) == true)

    private fun activeGate(): ActionGate? = when (motion.target) {
        true -> nextGate
        false -> skipGate
        null -> null
    }

    private fun updateAdmission() {
        if (!ready) return
        val active = canAnimateTransition()
        if (!active && (nextGate.hasFocus() || skipGate.hasFocus())) restoreActionFocus = true
        runtime.setStarted(active)
        nextGate.admit(active && motion.target == true)
        skipGate.admit(active && motion.target == false)
        activeGate()?.bringToFront()
        if (!active) settle()
        else if (restoreActionFocus) {
            restoreActionFocus = false
            val focused = rootView.findFocus()
            if (focused == null || focused === rootView || focused === this ||
                focused === nextGate.findFocus() || focused === skipGate.findFocus()) {
                activeGate()?.requestActionFocus()
            }
        }
    }

    private fun publish() {
        nextGate.alpha = motion.nextAlpha.coerceIn(0f, 1f)
        skipGate.alpha = motion.skipAlpha.coerceIn(0f, 1f)
        nextGate.visibility = if (motion.target == true || motion.running) VISIBLE else GONE
        skipGate.visibility = if (motion.target == false || motion.running) VISIBLE else GONE
    }

    private fun settle() {
        frames.cancel()
        motion.settle()
        publish()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (closed) return
        attached = true
        owner = findViewTreeLifecycleOwner()
        owner?.lifecycle?.addObserver(observer)
        updateAdmission()
    }

    override fun onDetachedFromWindow() {
        if (nextGate.hasFocus() || skipGate.hasFocus()) restoreActionFocus = true
        attached = false
        owner?.lifecycle?.removeObserver(observer)
        owner = null
        runtime.setStarted(false)
        nextGate.admit(false)
        skipGate.admit(false)
        settle()
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (ready) updateAdmission()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (ready) updateAdmission()
    }

    override fun close() {
        if (closed) return
        closed = true
        owner?.lifecycle?.removeObserver(observer)
        owner = null
        updateAdmission()
        runtime.close()
    }
}

/** Default Crossfade tween; the pinned native transition retains raw velocity on reversal. */
internal class PermissionActionMotion {
    private val next = value(0f)
    private val skip = value(0f)
    private var lastFrame: Long? = null
    private var playTime = 0L
    var target: Boolean? = null
        private set
    val running get() = next.running || skip.running
    val nextAlpha get() = next.value
    val skipAlpha get() = skip.value

    fun target(value: Boolean, animate: Boolean) {
        if (target == value) return
        val initial = target == null
        target = value
        if (initial || !animate) {
            settle()
            return
        }
        next.target(if (value) 1f else 0f, SPEC, playTime)
        skip.target(if (value) 0f else 1f, SPEC, playTime)
    }

    fun frame(time: Long, scale: Float) {
        if (!running) return
        val previous = lastFrame
        lastFrame = time
        if (scale > 0f && previous != null) {
            playTime += ((time - previous).coerceAtLeast(0L) / scale.toDouble()).roundToLong()
        }
        next.frame(playTime, scale <= 0f)
        skip.frame(playTime, scale <= 0f)
        if (!running) { lastFrame = null; playTime = 0L }
    }

    fun settle() {
        next.snap(if (target == true) 1f else 0f)
        skip.snap(if (target == false) 1f else 0f)
        lastFrame = null
        playTime = 0L
    }

    private fun value(initial: Float) = TransitionValue(
        initial, Float.VectorConverter, SpringSpec<Float>(visibilityThreshold = .01f),
        { AnimationVector1D(0f) },
    )

    private companion object {
        val SPEC = TweenSpec<Float>(300, 0, FastOutSlowInEasing)
    }
}

/** Ends input sequences at authority changes, without dimming the outgoing native control. */
private class ActionGate(context: Context, private val action: View) : FrameLayout(context) {
    private var admitted = false
    private var gesture = false
    private var key: Int? = null
    private val originalFocusable = action.isFocusable
    private val originalTouchFocusable = action.isFocusableInTouchMode
    private val originalAccessibility = action.importantForAccessibility

    init { addView(action, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)) }

    fun admit(value: Boolean) {
        if (admitted != value || !value) {
            admitted = value
            if (gesture) {
                val now = SystemClock.uptimeMillis()
                val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
                try { super.dispatchTouchEvent(cancel) } finally { cancel.recycle() }
            }
            gesture = false
            key = null
            action.cancelPendingInputEvents()
            action.isPressed = false
            action.clearFocus()
        }
        // PermissionStyle.refresh() rebinds native button flags before every state rebind.
        action.isFocusable = value && originalFocusable
        action.isFocusableInTouchMode = value && originalTouchFocusable
        action.importantForAccessibility = if (value) originalAccessibility else IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        importantForAccessibility = if (value) IMPORTANT_FOR_ACCESSIBILITY_NO else IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    fun requestActionFocus() { if (admitted) action.requestFocus() }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (!admitted) return false
        if (event.actionMasked == MotionEvent.ACTION_DOWN) gesture = true
        if (!gesture) return true
        val handled = super.dispatchTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) gesture = false
        return handled
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (!admitted) return false
        if (!isNativeClickActivationKey(event.keyCode)) return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) key = event.keyCode
        if (event.action == KeyEvent.ACTION_UP && key != event.keyCode) return true
        val handled = super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_UP) key = null
        return handled
    }
}
