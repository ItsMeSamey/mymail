package app.smallthings.email.compat.feature.account.common.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import android.provider.Settings
import android.view.Choreographer
import kotlin.math.roundToInt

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
