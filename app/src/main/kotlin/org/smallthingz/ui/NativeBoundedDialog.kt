// SPDX-License-Identifier: Apache-2.0
// Modified from SmallThingz/native-ui-components 7344e44. Dialog behavior now runs in Kotlin.
package org.smallthingz.ui

import android.content.Context
import android.view.View
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.roundToInt

/** The header stays fixed while the body and footer scroll independently. */
class NativeBoundedDialog @JvmOverloads constructor(
    context: Context, private val header: View?, private val body: View, private val footer: View, private val scrollingBody: View? = null,
) : ViewGroup(context) {
    private fun viewport(content: View) = ScrollView(context).apply {
        addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }
    private val bodyViewport = if (scrollingBody == null) viewport(body) else body
    private val footerScroll = viewport(footer)
    private val bounds = IntArray(12)
    internal var bodyLineForViewport: TextView? = body as? TextView
    internal var onWindowEnvironmentChanged: (() -> Unit)? = null
    internal var onWindowInputInterrupted: (() -> Unit)? = null

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        onWindowEnvironmentChanged?.invoke()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE) onWindowInputInterrupted?.invoke()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (isAttachedToWindow && (visibility != VISIBLE || !isShown)) onWindowInputInterrupted?.invoke()
    }

    init {
        header?.let { addView(it) }
        addView(bodyViewport)
        addView(footerScroll)
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val width = MeasureSpec.getSize(widthSpec)
        val budget = if (MeasureSpec.getMode(heightSpec) == MeasureSpec.UNSPECIFIED)
            rootView.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        else MeasureSpec.getSize(heightSpec)
        val inset = (20f * resources.displayMetrics.density).roundToInt()
        val text = bodyLineForViewport
        val minimumBody = text?.let {
            // Include the first line's glyph overhang when font padding is enabled.
            val metrics = it.paint.fontMetricsInt
            val top = if (it.includeFontPadding) metrics.ascent - metrics.top else 0
            it.compoundPaddingTop + top + it.lineHeight
        } ?: 0
        val target = (48f * resources.displayMetrics.density).roundToInt()
        val side = minOf(inset, width / 8)
        val innerWidth = (width - 2 * side).coerceAtLeast(1)
        val top = minOf(side, budget / 8)
        header?.let {
            it.measure(MeasureSpec.makeMeasureSpec(innerWidth, MeasureSpec.AT_MOST),
                MeasureSpec.makeMeasureSpec(budget / 2, MeasureSpec.AT_MOST))
            bounds[0] = (width - it.measuredWidth) / 2
            bounds[1] = top
            bounds[2] = bounds[0] + it.measuredWidth
            bounds[3] = top + it.measuredHeight
        }
        val bodyTop = if (header == null) top else bounds[3]
        val remaining = (budget - bodyTop).coerceAtLeast(0)
        val footerLimit = remaining - minOf(inset, remaining / 3)
        val exact = MeasureSpec.makeMeasureSpec(innerWidth, MeasureSpec.EXACTLY)
        footer.measure(exact, MeasureSpec.makeMeasureSpec(footerLimit, MeasureSpec.UNSPECIFIED))
        val footerHeight = minOf(footerLimit, footer.measuredHeight)
        val bodyLimit = remaining - footerHeight
        // A recycling body must never inflate the full list to probe its natural height.
        val bodyMode = if (scrollingBody == null) MeasureSpec.UNSPECIFIED else MeasureSpec.AT_MOST
        body.measure(exact, MeasureSpec.makeMeasureSpec(bodyLimit, bodyMode))
        val bodyHeight = minOf(body.measuredHeight, bodyLimit)
        // Borrow footer space for a complete first line, preserving one full action target.
        val transfer = minOf(minimumBody - bodyHeight, body.measuredHeight - bodyHeight, footerHeight - target)
            .coerceAtLeast(0)
        val height = bodyTop + bodyHeight + footerHeight
        bounds[4] = side
        bounds[5] = bodyTop
        bounds[6] = width - side
        bounds[7] = bodyTop + bodyHeight + transfer
        bounds[8] = side
        bounds[9] = bounds[7]
        bounds[10] = width - side
        bounds[11] = height
        measureViewport(bodyViewport, 4)
        measureViewport(footerScroll, 8)
        setMeasuredDimension(resolveSize(width, widthSpec), resolveSize(height, heightSpec))
    }

    private fun measureViewport(view: View, offset: Int) {
        view.measure(MeasureSpec.makeMeasureSpec(bounds[offset + 2] - bounds[offset], MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(bounds[offset + 3] - bounds[offset + 1], MeasureSpec.EXACTLY))
    }

    private var edgeDirection = 1
    private var allowsDrag: (() -> Boolean)? = null
    private var dismissDrag: (() -> Unit)? = null
    private var scroller: View? = null
    private var downX = 0f
    private var downY = 0f
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var velocity: VelocityTracker? = null
    private var captured = false
    private var dragDisallowed = false
    private var resetDragOrigin = false
    private var ignoreUntilUp = false

    override fun requestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
        if (disallowIntercept != dragDisallowed) resetDragOrigin = true
        dragDisallowed = disallowIntercept
        super.requestDisallowInterceptTouchEvent(disallowIntercept)
    }

    internal fun bindDismissDrag(direction: Int, allows: () -> Boolean, dismiss: () -> Unit) {
        edgeDirection = direction
        allowsDrag = allows
        dismissDrag = dismiss
    }

    internal fun cancelDrag() {
        velocity?.recycle()
        velocity = null
        scroller = null
        if (captured) {
            captured = false
            ignoreUntilUp = true
            translationY = 0f
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            cancelDrag()
            ignoreUntilUp = false
            dragDisallowed = false
            resetDragOrigin = false
            if (allowsDrag?.invoke() == true && event.flags and MotionEvent.FLAG_WINDOW_IS_OBSCURED == 0) {
                downX = event.rawX
                downY = event.rawY
                scroller = when {
                    event.y >= footerScroll.top && event.y < footerScroll.bottom -> footerScroll
                    event.y >= bodyViewport.top && event.y < bodyViewport.bottom -> scrollingBody ?: bodyViewport
                    else -> null
                }
                velocity = VelocityTracker.obtain()
            }
        }
        if (event.pointerCount != 1 || action == MotionEvent.ACTION_CANCEL ||
            event.flags and MotionEvent.FLAG_WINDOW_IS_OBSCURED != 0 || allowsDrag?.invoke() != true) cancelDrag()
        if (ignoreUntilUp) return true
        val tracker = velocity ?: return super.dispatchTouchEvent(event)
        if (!captured && (dragDisallowed || resetDragOrigin)) {
            downX = event.rawX
            downY = event.rawY
            tracker.clear()
            resetDragOrigin = false
        }
        val sample = MotionEvent.obtain(event)
        sample.setLocation(event.rawX, event.rawY)
        tracker.addMovement(sample)
        sample.recycle()
        val displacement = edgeDirection * (event.rawY - downY)
        if (action == MotionEvent.ACTION_MOVE && !captured && !dragDisallowed) {
            if (scroller?.canScrollVertically(-edgeDirection) == true) {
                downX = event.rawX
                downY = event.rawY
            } else if (displacement > slop && displacement > kotlin.math.abs(event.rawX - downX)) {
                val cancel = MotionEvent.obtain(event)
                cancel.action = MotionEvent.ACTION_CANCEL
                super.dispatchTouchEvent(cancel)
                cancel.recycle()
                captured = true
            }
        }
        if (captured) {
            val distance = (displacement - slop).coerceIn(0f, height.toFloat())
            translationY = edgeDirection * distance
            if (action == MotionEvent.ACTION_UP) {
                tracker.computeCurrentVelocity(1000)
                val dismiss = shouldDismiss(distance, edgeDirection * tracker.yVelocity, resources.displayMetrics.density)
                captured = false
                cancelDrag()
                if (dismiss) dismissDrag?.invoke() else translationY = 0f
            }
            return true
        }
        if (action == MotionEvent.ACTION_UP) cancelDrag()
        val childHandled = super.dispatchTouchEvent(event)
        return childHandled || action == MotionEvent.ACTION_DOWN
    }

    override fun onDetachedFromWindow() {
        cancelDrag()
        super.onDetachedFromWindow()
    }

    private fun shouldDismiss(distance: Float, velocity: Float, density: Float): Boolean =
        distance.isFinite() && velocity.isFinite() && density.isFinite() && density > 0f &&
            distance > 0f && (distance >= 56f * density || velocity >= 125f * density)

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        fun place(view: View, i: Int) = view.layout(bounds[i], bounds[i + 1], bounds[i + 2], bounds[i + 3])
        header?.let { place(it, 0) }
        place(bodyViewport, 4)
        place(footerScroll, 8)
    }
}
