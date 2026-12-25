package app.smallthings.email.compat.feature.account.common.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.provider.Settings
import android.util.TypedValue
import android.view.Choreographer
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import app.smallthings.email.compat.feature.account.common.domain.entity.InteractionMode
import app.smallthings.email.core.ui.nativeui.mailTextMetrics
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import org.smallthingz.ui.NativeRichTextView

internal fun NativeRichTextView.bindAccountStatusTypography() {
    val metrics = mailTextMetrics(context, 20f, 28f)
    setTextSize(TypedValue.COMPLEX_UNIT_PX, metrics.fontSizePx)
    setLineHeight(metrics.lineHeightPx.roundToInt())
}

internal interface AccountFrameClock {
    val durationScale: Float
    fun post(frame: Choreographer.FrameCallback)
    fun remove(frame: Choreographer.FrameCallback)
}

internal class AndroidAccountFrameClock(private val context: Context) : AccountFrameClock {
    override val durationScale get() = Settings.Global.getFloat(context.contentResolver,
        Settings.Global.ANIMATOR_DURATION_SCALE, 1f).coerceAtLeast(0f)
    override fun post(frame: Choreographer.FrameCallback) = Choreographer.getInstance().postFrameCallback(frame)
    override fun remove(frame: Choreographer.FrameCallback) = Choreographer.getInstance().removeFrameCallback(frame)
}

/** Cancel even a frame already captured by the platform. */
internal class AccountFrames(
    private val clock: AccountFrameClock,
    private val running: () -> Boolean,
    private val sample: (Long, Float) -> Unit,
) {
    private var pending: Choreographer.FrameCallback? = null
    val durationScale get() = clock.durationScale
    fun request() {
        if (!running() || pending != null) return
        val frame = object : Choreographer.FrameCallback {
            override fun doFrame(time: Long) {
                if (pending !== this) return
                pending = null
                sample(time, durationScale)
                request()
            }
        }
        pending = frame
        clock.post(frame)
    }
    fun cancel() {
        pending?.let(clock::remove)
        pending = null
    }
}

internal data class AccountContentSize(val width: Int, val height: Int)

/** Same key as the original ContentLoadingErrorView; form edits are deliberately excluded. */
internal data class AccountStatusContentKey(val isLoading: Boolean, val error: Any?)

/** Retains outgoing account content and reuses its sampled pose if a request reverses. */
internal class AccountStatusMotion {
    internal class Scalar(initial: Float) {
        var value = initial
            private set
        var target = initial
            private set
        var running = false
            private set
        private var origin = initial
        private var velocity = 0f
        private var initialVelocity = 0f
        private var start = 0L
        private var durationMs = 0
        private var delayMs = 0

        fun target(next: Float, time: Long, duration: Int = 0, delay: Int = 0, force: Boolean = false) {
            if (!force && target == next) return
            origin = value
            initialVelocity = velocity
            target = next
            start = time
            durationMs = duration
            delayMs = delay
            running = origin != next || velocity != 0f
        }

        fun frame(time: Long, finish: Boolean) {
            if (!running) return
            val elapsed = ((time - start) / 1_000_000f - delayMs).coerceAtLeast(0f)
            if (finish || durationMs > 0 && elapsed >= durationMs) {
                snap(target)
                return
            }
            if (durationMs > 0) {
                val t = elapsed / durationMs
                val delta = target - origin
                val mix = easing.getInterpolation(t)
                value = origin + delta * mix
                val next = (t + .001f).coerceAtMost(1f)
                velocity = if (elapsed == 0f || next == t) 0f else
                    delta * (easing.getInterpolation(next) - mix) * 1000f / ((next - t) * durationMs)
            } else {
                // Critically damped size and exit-scale spring, stiffness 400 per second squared.
                val seconds = elapsed / 1000f
                val offset = origin - target
                val slope = initialVelocity + 20f * offset
                val decay = exp(-20f * seconds)
                value = target + (offset + slope * seconds) * decay
                velocity = (initialVelocity - 20f * slope * seconds) * decay
                if (abs(value - target) < .001f && abs(velocity) < .01f) snap(target)
            }
        }

        fun snap(next: Float) {
            target = next
            value = next
            velocity = 0f
            running = false
        }
    }

    private companion object {
        val easing by lazy { FastOutSlowInInterpolator() }
    }

    internal class Layer(val key: AccountStatusContentKey, entering: Boolean) {
        val alpha = Scalar(if (entering) 0f else 1f)
        val scale = Scalar(if (entering) .92f else 1f)
    }

    val layers = mutableListOf<Layer>()
    var current: Layer? = null
        private set
    private val width = Scalar(0f)
    private val height = Scalar(0f)
    val size get() = AccountContentSize(width.value.roundToInt(), height.value.roundToInt())
    private var playTime = 0.0
    private var previousFrame: Long? = null
    private var measured = false
    private var changing = false
    val running get() = layers.any { it.alpha.running || it.scale.running } || width.running || height.running

    fun target(key: AccountStatusContentKey, animate: Boolean): Boolean {
        if (current?.key == key) return false
        val previous = current
        if (!animate || previous == null) {
            layers.clear()
            current = Layer(key, entering = false).also(layers::add)
            changing = false
            width.snap(width.target)
            height.snap(height.target)
            previousFrame = null
            return true
        }
        val time = playTime.toLong()
        previous.alpha.target(0f, time, duration = 90)
        // AnimatedContent has scaleIn, but no scaleOut: its exit fallback is spring400 to1.
        previous.scale.target(1f, time, force = true)
        val next = layers.firstOrNull { it.key == key } ?: Layer(key, entering = true).also(layers::add)
        current = next
        next.alpha.target(1f, time, duration = 220, delay = 90)
        next.scale.target(1f, time, duration = 220, delay = 90, force = true)
        changing = true
        return true
    }

    fun measured(target: AccountContentSize) {
        if (measured && changing) {
            width.target(target.width.toFloat(), playTime.toLong())
            height.target(target.height.toFloat(), playTime.toLong())
        } else {
            width.snap(target.width.toFloat())
            height.snap(target.height.toFloat())
        }
        measured = true
    }

    fun frame(nanos: Long, durationScale: Float) {
        require(durationScale >= 0f)
        val previous = previousFrame
        if (previous != null && durationScale > 0f) {
            playTime += (nanos - previous).coerceAtLeast(0L).toDouble() / durationScale
        }
        previousFrame = nanos
        val toEnd = durationScale == 0f
        layers.forEach {
            it.alpha.frame(playTime.toLong(), toEnd)
            it.scale.frame(playTime.toLong(), toEnd)
        }
        width.frame(playTime.toLong(), toEnd)
        height.frame(playTime.toLong(), toEnd)
        layers.removeAll { it !== current && !it.alpha.running && !it.scale.running }
        if (!running) {
            changing = false
            previousFrame = null
        }
    }

    fun pauseClock() { previousFrame = null }

    fun finish() {
        current?.let {
            layers.clear()
            layers += it
            it.alpha.snap(1f)
            it.scale.snap(1f)
        }
        width.snap(width.target)
        height.snap(height.target)
        changing = false
        previousFrame = null
    }
}

/**
 * Retains the live account form or save status. Outgoing actors are viewport-bounded, memory-only pixels: they
 * cannot keep an OAuth launcher, click listener, editor, or accessibility node alive.
 */
internal class NativeAccountStatusContent(
    context: Context,
    private val body: ViewGroup,
) : FrameLayout(context), AutoCloseable {
    private data class Snapshot(
        val bitmap: Bitmap,
        val bounds: Rect,
        val width: Int,
        val height: Int,
    )
    private val motion = AccountStatusMotion()
    private val snapshots = mutableMapOf<AccountStatusContentKey, Snapshot>()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private var owner: LifecycleOwner? = null
    private var closed = false
    private var waitingForLayout = false
    private val durationScale get() = Settings.Global.getFloat(context.contentResolver,
        Settings.Global.ANIMATOR_DURATION_SCALE, 1f).coerceAtLeast(0f)
    private var scheduled = false
    private val frame = Choreographer.FrameCallback { time ->
        scheduled = false
        motion.frame(time, durationScale)
        applyPresentation()
        discardFinishedSnapshots()
        requestLayout()
        invalidate()
        requestFrame()
    }
    private fun requestFrame() {
        if (scheduled || closed || !motion.running || !isAttachedToWindow ||
            owner?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) != true) return
        scheduled = true
        Choreographer.getInstance().postFrameCallback(frame)
    }
    private fun cancelFrame() {
        if (scheduled) Choreographer.getInstance().removeFrameCallback(frame)
        scheduled = false
    }
    private val observer = object : DefaultLifecycleObserver {
        override fun onStart(owner: LifecycleOwner) = updateStarted()
        override fun onStop(owner: LifecycleOwner) {
            cancelFrame()
            motion.pauseClock()
        }
        override fun onDestroy(owner: LifecycleOwner) = close()
    }

    init {
        clipChildren = true
        clipToPadding = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        addView(body, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    fun bindOwner(next: LifecycleOwner) {
        if (owner === next || closed) return
        owner?.lifecycle?.removeObserver(observer)
        owner = next
        next.lifecycle.addObserver(observer)
        updateStarted()
    }

    private fun canAnimateTransition() = !closed && isAttachedToWindow && isLaidOut && !waitingForLayout &&
        owner?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) == true &&
        durationScale > 0f

    /** Called before the existing renderer mutates any retained controls. */
    fun begin(key: AccountStatusContentKey) {
        if (closed || motion.current?.key == key) return
        val previous = motion.current
        val animate = previous != null && canAnimateTransition()
        val snapshot = if (animate) snapshot() else null
        if (snapshot != null && previous != null) {
            snapshots.remove(previous.key)?.bitmap?.recycle()
            snapshots[previous.key] = snapshot
        }
        // Revoke queued work on the old live body before the renderer hides/removes its controls.
        cancelPendingInput(body)
        motion.target(key, animate && snapshot != null)
        snapshots.remove(key)?.bitmap?.recycle()
        discardFinishedSnapshots()
        applyPresentation()
        waitingForLayout = true
    }

    /** Caller visibility/removal is already committed; only the new body has live authority. */
    fun rendered() {
        if (closed) return
        requestLayout()
        invalidate()
    }

    private fun snapshot(): Snapshot? {
        val bounds = Rect()
        if (!body.getLocalVisibleRect(bounds) || bounds.isEmpty) return null
        bounds.intersect(0, 0, body.width, body.height)
        if (bounds.isEmpty) return null
        // Bound storage to the visible viewport, never the potentially long scrollable form.
        var bitmap: Bitmap? = null
        return try {
            val image = Bitmap.createBitmap(bounds.width(), bounds.height(), Bitmap.Config.ARGB_8888)
            bitmap = image
            val canvas = Canvas(image)
            canvas.translate(-bounds.left.toFloat(), -bounds.top.toFloat())
            body.draw(canvas)
            Snapshot(image, Rect(bounds), body.width, body.height)
        } catch (_: OutOfMemoryError) {
            bitmap?.recycle()
            null
        } catch (_: IllegalArgumentException) {
            bitmap?.recycle()
            null
        }
    }

    private fun cancelPendingInput(view: View) {
        view.cancelPendingInputEvents()
        view.cancelLongPress()
        if (view is ViewGroup) for (index in 0 until view.childCount) cancelPendingInput(view.getChildAt(index))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // Forward the original ScrollView/weighted-column constraints to the same retained body.
        body.measure(widthMeasureSpec, heightMeasureSpec)
        motion.measured(AccountContentSize(body.measuredWidth, body.measuredHeight))
        val size = motion.size
        setMeasuredDimension(
            resolveSize(size.width.coerceAtLeast(0), widthMeasureSpec),
            resolveSize(size.height.coerceAtLeast(0), heightMeasureSpec),
        )
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        body.layout(0, 0, body.measuredWidth, body.measuredHeight)
        waitingForLayout = false
        applyPresentation()
        if (owner?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) == true) requestFrame()
    }

    private fun applyPresentation() {
        val current = motion.current
        body.alpha = current?.alpha?.value?.coerceIn(0f, 1f) ?: 1f
        body.scaleX = current?.scale?.value ?: 1f
        body.scaleY = body.scaleX
        body.pivotX = body.measuredWidth / 2f
        body.pivotY = body.measuredHeight / 2f
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (motion.current == null) {
            super.dispatchDraw(canvas)
            return
        }
        val clip = canvas.save()
        canvas.clipRect(0, 0, width, height)
        // Keep source insertion order on reversal, rather than always placing the live actor on top.
        motion.layers.forEach { layer ->
            if (layer === motion.current) {
                drawChild(canvas, body, drawingTime)
            } else {
                snapshots[layer.key]?.let { snapshot ->
                    val saved = canvas.save()
                    val scale = layer.scale.value
                    canvas.scale(scale, scale, snapshot.width / 2f, snapshot.height / 2f)
                    paint.alpha = (layer.alpha.value.coerceIn(0f, 1f) * 255f).roundToInt()
                    canvas.drawBitmap(snapshot.bitmap, snapshot.bounds.left.toFloat(),
                        snapshot.bounds.top.toFloat(), paint)
                    canvas.restoreToCount(saved)
                }
            }
        }
        canvas.restoreToCount(clip)
    }

    private fun discardFinishedSnapshots() {
        val active = motion.layers.filter { it !== motion.current }.map { it.key }.toSet()
        val iterator = snapshots.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.key !in active) {
                entry.value.bitmap.recycle()
                iterator.remove()
            }
        }
    }

    private fun clearSnapshots() {
        snapshots.values.forEach { it.bitmap.recycle() }
        snapshots.clear()
    }

    private fun updateStarted() {
        val started = !closed && isAttachedToWindow &&
            owner?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) == true
        if (started) requestFrame() else cancelFrame()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateStarted()
    }

    override fun onDetachedFromWindow() {
        settleTransition()
        super.onDetachedFromWindow()
    }

    /** Outgoing pixels cannot rebind to a new palette, font scale or geometry. */
    fun settleTransition() {
        cancelFrame()
        motion.finish()
        waitingForLayout = false
        clearSnapshots()
        applyPresentation()
    }

    override fun close() {
        if (closed) return
        closed = true
        owner?.lifecycle?.removeObserver(observer)
        owner = null
        cancelFrame()
        motion.finish()
        clearSnapshots()
        applyPresentation()
    }
}

/**
 * Interface for screens that can be used in different interaction modes.
 */
interface WithInteractionMode {
    val mode: InteractionMode
}

object WizardConstants {
    const val CONTINUE_NEXT_DELAY = 500L
}
