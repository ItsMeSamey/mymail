package app.smallthings.email.feature.mail.message.list.internal.ui.dialog

import android.content.Context
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import kotlinx.coroutines.CoroutineScope
import smallthingz.ui.animation.TransitionValue
import smallthingz.ui.animation.core.AnimationVector1D
import smallthingz.ui.animation.core.AnimationVector2D
import smallthingz.ui.animation.core.FastOutSlowInEasing
import smallthingz.ui.animation.core.Spring
import smallthingz.ui.animation.core.SpringSpec
import smallthingz.ui.animation.core.TweenSpec
import smallthingz.ui.animation.core.VectorConverter
import smallthingz.ui.animation.view.ViewFrameLoop
import smallthingz.ui.unit.IntOffset
import smallthingz.ui.unit.IntSize
import kotlin.math.roundToLong

/** Source class-keyed horizontal body transition, or its nested Boolean loading crossfade. */
internal class ArchivePaneMotion(
    context: Context,
    scope: CoroutineScope,
    private val crossfade: Boolean = false,
) : ViewGroup(context), AutoCloseable {
    internal class Pane(context: Context, val key: Any, val content: View, val dispose: () -> Unit) : FrameLayout(context) {
        var admitted = false
            set(value) {
                field = value
                descendantFocusability = if (value) FOCUS_AFTER_DESCENDANTS else FOCUS_BLOCK_DESCENDANTS
                importantForAccessibility = if (value) IMPORTANT_FOR_ACCESSIBILITY_AUTO else IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                if (!value) { cancelPendingInputEvents(); clearFocus() }
            }
        override fun onInterceptTouchEvent(event: MotionEvent) = !admitted || super.onInterceptTouchEvent(event)
        override fun dispatchKeyEvent(event: KeyEvent) = if (admitted) super.dispatchKeyEvent(event) else true
        init { addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)) }
    }
    private class Entry(val pane: Pane, x: Int, alpha: Float) {
        val offset = TransitionValue(IntOffset(x, 0), IntOffset.VectorConverter, offsetSpec) { AnimationVector2D(0f, 0f) }
        val fade = TransitionValue(alpha, Float.VectorConverter, fadeInterruption) { AnimationVector1D(0f) }
        val running get() = offset.running || fade.running
    }
    private val entries = mutableListOf<Entry>()
    private var current: Entry? = null
    private var stateToken: Any? = null
    private var active = false
    private var closed = false
    private var playTime = 0L
    private var previousFrame: Long? = null
    private var resizing = false
    private val size = TransitionValue(IntSize.Zero, IntSize.VectorConverter, sizeSpec) { AnimationVector2D(0f, 0f) }
    private val frames = ViewFrameLoop(this, scope, { !closed && active && running }, ::sample)
    private val running get() = entries.any { it.running } || size.running

    init { clipChildren = true; clipToPadding = true }

    val isResizingContent: Boolean get() = resizing

    fun currentContent(): View? = current?.pane?.content

    fun owns(content: View): Boolean = !closed && active && current?.pane?.content === content

    fun setStarted(value: Boolean) {
        active = value
        if (!value) settle()
        current?.pane?.admitted = value
    }

    fun show(key: Any, transitionState: Any = key, factory: () -> Pair<View, () -> Unit>): View {
        check(!closed)
        val changed = transitionState != stateToken
        stateToken = transitionState
        if (current?.pane?.key == key) {
            // Content keys retain the pane; full transition state still drives SizeTransform.
            if (changed && !crossfade && active && isAttachedToWindow && width > 0) {
                if (frames.durationScale > 0f) resizing = true else settle()
                requestLayout()
            }
            return checkNotNull(current).pane.content
        }
        val old = current
        val animate = old != null && active && isAttachedToWindow && width > 0 && frames.durationScale > 0f
        val next = entries.firstOrNull { it.pane.key == key } ?: factory().let { (view, close) ->
            Entry(Pane(context, key, view, close), if (animate && !crossfade) width else 0, if (animate && crossfade) 0f else 1f)
                .also { entries += it; addView(it.pane) }
        }
        current = next
        entries.forEach { entry ->
            entry.pane.admitted = entry === next && active
            if (animate) {
                if (crossfade) entry.fade.target(if (entry === next) 1f else 0f, fadeSpec, playTime)
                else entry.offset.target(IntOffset(if (entry === next) 0 else -width, 0), offsetSpec, playTime)
            }
        }
        resizing = animate && !crossfade
        if (!animate) settle() else { publish(); frames.request() }
        requestLayout()
        return next.pane.content
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val available = MeasureSpec.getSize(widthMeasureSpec)
        entries.forEach {
            it.pane.measure(MeasureSpec.makeMeasureSpec(available, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        }
        val target = IntSize(available, current?.pane?.measuredHeight ?: 0)
        if (crossfade) {
            size.snap(IntSize(available, entries.maxOfOrNull { it.pane.measuredHeight } ?: 0))
        } else if (resizing && size.value != IntSize.Zero) {
            size.target(target, sizeSpec, playTime)
        } else size.snap(target)
        setMeasuredDimension(resolveSize(size.value.width, widthMeasureSpec), resolveSize(size.value.height, heightMeasureSpec))
        if (running) frames.request() else resizing = false
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        entries.forEach { it.pane.layout(0, 0, it.pane.measuredWidth, it.pane.measuredHeight) }
    }

    private fun sample(time: Long, scale: Float) {
        val previous = previousFrame
        previousFrame = time
        // Live scale changes affect future deltas, preserving the already presented pose.
        if (scale > 0f && previous != null) playTime += ((time - previous).coerceAtLeast(0L) / scale.toDouble()).roundToLong()
        entries.forEach { it.offset.frame(playTime, scale <= 0f); it.fade.frame(playTime, scale <= 0f) }
        size.frame(playTime, scale <= 0f)
        publish()
        requestLayout()
        if (!running) settle()
    }

    private fun publish() {
        entries.forEach { it.pane.translationX = it.offset.value.x.toFloat(); it.pane.alpha = it.fade.value }
    }

    fun settle() {
        frames.cancel()
        val retained = current
        entries.toList().forEach { entry ->
            if (entry !== retained) {
                entry.pane.admitted = false
                entries.remove(entry)
                removeView(entry.pane)
                entry.pane.dispose()
            }
        }
        retained?.let {
            it.offset.snap(IntOffset.Zero); it.fade.snap(1f)
            it.pane.translationX = 0f; it.pane.alpha = 1f
        }
        size.snap(IntSize(width, retained?.pane?.measuredHeight ?: 0))
        playTime = 0L; previousFrame = null; resizing = false
        requestLayout()
    }

    override fun onDetachedFromWindow() { settle(); super.onDetachedFromWindow() }

    override fun close() {
        if (closed) return
        closed = true; active = false; current = null
        settle()
    }

    private companion object {
        val offsetSpec = SpringSpec(stiffness = Spring.StiffnessMediumLow, visibilityThreshold = IntOffset(1, 1))
        val sizeSpec = SpringSpec(stiffness = Spring.StiffnessMediumLow, visibilityThreshold = IntSize(1, 1))
        val fadeInterruption = SpringSpec<Float>(visibilityThreshold = .01f)
        val fadeSpec = TweenSpec<Float>(durationMillis = 300, easing = FastOutSlowInEasing)
    }
}
