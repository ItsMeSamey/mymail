// SPDX-License-Identifier: Apache-2.0
// Modified from SmallThingz/native-ui-components 7344e44. Ported the Android window adapter to Kotlin.
package org.smallthingz.ui

import android.content.Context
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.Window
import android.view.WindowManager
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.roundToInt
import smallthingz.ui.components.NativeColorScheme

class InspectionWindowInput(
    modal: Window,
    anchor: Window,
    private val scene: NativeInspection,
    private val owner: Owner,
) : AutoCloseable, View.OnAttachStateChangeListener, ViewTreeObserver.OnWindowFocusChangeListener {
    interface Owner {
        fun hide(hidden: Runnable, interrupted: Runnable)
        fun beforeEvent() {}
        fun finish(selected: Boolean)
        fun finishEffect(effect: Int) = finish(effect == NativeInspection.SELECTED)
    }

    private val root = modal.decorView
    private var resumed = false
    private var closed = false
    private var observer: ViewTreeObserver? = null

    init {
        if (anchor.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0) {
            modal.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        root.addOnAttachStateChangeListener(this)
        if (root.isAttachedToWindow) onViewAttachedToWindow(root)
    }

    fun setResumed(value: Boolean) {
        resumed = value
        syncActive()
    }

    private fun syncActive() {
        val active = resumed && root.isAttachedToWindow && root.hasWindowFocus() &&
            root.isShown && root.windowVisibility == View.VISIBLE
        send(scene.revision(), 0, if (active) NativeInspection.ACTIVE else NativeInspection.INACTIVE, 0, 0, 0f)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) = syncActive()

    override fun onViewAttachedToWindow(view: View) {
        if (closed) return
        observer = root.viewTreeObserver.also { it.addOnWindowFocusChangeListener(this) }
        syncActive()
    }

    override fun onViewDetachedFromWindow(view: View) = close()

    fun send(revision: Long, transition: Long, kind: Int, target: Int, source: Int, progress: Float) {
        if (closed) return
        owner.beforeEvent()
        val before = scene.phase()
        val original = scene.transition()
        val effect = scene.event(revision, transition, kind, target, source, progress)
        if (effect != NativeInspection.NONE) {
            owner.finishEffect(effect)
        } else if (scene.phase() == NativeInspection.HIDING &&
            (before != NativeInspection.HIDING || original != scene.transition())
        ) {
            val token = scene.transition()
            val version = scene.revision()
            owner.hide(
                { send(version, token, NativeInspection.HIDDEN, 0, 0, 0f) },
                { send(version, token, NativeInspection.HIDE_INTERRUPTED, 0, 0, 0f) },
            )
        }
    }

    fun cancelContentInput() = send(scene.revision(), 0, NativeInspection.CANCEL_INPUT, 0, 0, 0f)

    override fun close() {
        if (closed) return
        closed = true
        observer?.takeIf { it.isAlive }?.removeOnWindowFocusChangeListener(this)
        observer = null
        root.removeOnAttachStateChangeListener(this)
        scene.close()
    }
}

// SPDX-License-Identifier: Apache-2.0
// Modified from SmallThingz/native-ui-components 7344e44. Dialog behavior now runs in Kotlin.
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

// Modified for MyMail from SmallThingz/native-ui-components 7344e44, Apache-2.0.
/** Geometry in host pixels. Keep the array contract used by the pinned ChoiceWindow. */
internal object NativeChoiceWindow {
    private const val FIELD = 0
    private const val WRAPPED_MENU = 2
    private const val COMMAND = 3

    /** Marked ordinal, initial selection, then display-to-source ordinals. */
    fun orderNative(count: Int, selected: Int, footer: Boolean, currentFirst: Boolean): IntArray? {
        if (count !in 0..65535 || selected !in -1 until count) return null
        val currentOnly = count == 1 && selected == 0
        if (!footer && (count == 0 || currentOnly)) return null
        val start = if (currentFirst) selected.coerceAtLeast(0) else 0
        val marked = selected - start
        return IntArray(count + 2) { index ->
            when (index) {
                0 -> marked
                1 -> if (currentOnly) -1 else marked
                else -> (start + index - 2) % count
            }
        }
    }

    fun layoutNative(facts: IntArray, result: IntArray, measureWidth: Boolean): Boolean {
        if (facts.size != 22 || result.size != 20) return false
        val kind = facts[0]
        val anchorX = facts[1]
        val anchorY = facts[2]
        val anchorWidth = facts[3]
        val anchorHeight = facts[4]
        val hostWidth = facts[5]
        val hostHeight = facts[6]
        if (kind !in FIELD..COMMAND || minOf(anchorWidth, anchorHeight, hostWidth, hostHeight) <= 0) return false

        val left = if (kind == FIELD) 0 else facts[7].coerceIn(0, hostWidth)
        val top = facts[8].coerceIn(0, hostHeight)
        val right = if (kind == FIELD) hostWidth else facts[9].coerceIn(0, hostWidth)
        val bottom = facts[10].coerceIn(0, hostHeight)
        if (left >= right || top >= bottom) return false
        val rtl = facts[11] != 0
        val width = if (kind == FIELD) anchorWidth else maxOf(anchorWidth, facts[12]).coerceAtMost(right - left)
        result.fill(0)
        result[2] = width
        if (measureWidth) return true

        val gap = facts[13]
        val indicator = facts[14]
        val measuredRow = facts[15]
        val footer = facts[16]
        val cursor = facts[17]
        val rows = facts[18]
        if (minOf(gap, indicator, footer) < 0 || rows !in 0..65535) return false
        // A standalone command remains left-aligned even under RTL.
        val x = anchorX.toLong() + if (rtl && kind != COMMAND) anchorWidth - width else 0
        result[0] = if (kind == FIELD) anchorX else x.coerceIn(left.toLong(), (right - width).toLong()).toInt()
        if (kind == COMMAND) {
            val height = minOf(footer, bottom - top)
            result[6] = 1
            result[8] = anchorY.coerceIn(top, bottom - height)
            result[9] = height
            return true
        }

        if (cursor !in 0 until rows || footer.toLong() + gap >= bottom - top) return false
        val pickerBottom = bottom - footer - gap
        val desired = when (kind) {
            FIELD -> anchorHeight
            WRAPPED_MENU -> maxOf(anchorHeight, measuredRow)
            else -> measuredRow
        }
        val row = minOf(desired, pickerBottom - top)
        if (row <= 0) return false
        val slot = anchorY.coerceIn(top, pickerBottom - row)
        val above = (slot - top) / row
        val below = (pickerBottom - slot - row) / row
        val custom = facts[19] != -1 || facts[20] != -1
        val viewport = ChoiceViewport(rows, cursor, above, below)
        val first = if (custom) facts[19] else viewport.first
        val count = if (custom) facts[20] else viewport.visible
        if (first !in 0 until rows || count !in 1..(rows - first)) return false

        val single = kind != FIELD && count == 1
        val inset = if (single && first > 0) minOf(indicator, slot - top) else 0
        val height = count.toLong() * row + inset
        val offset = (cursor - first).toLong() * row
        val y = slot - offset - inset
        val footerY = y + height + gap
        if (height > Int.MAX_VALUE || !offset.fitsInt() || !y.fitsInt() || !footerY.fitsInt()) return false

        result[1] = y.toInt()
        result[3] = height.toInt()
        result[4] = first
        result[5] = count
        result[6] = row
        result[7] = inset
        result[8] = footerY.toInt()
        result[9] = footer
        result[10] = if (first > 0) 1 else 0
        result[11] = if (first + count < rows) 1 else 0
        result[12] = if (single) 1 else 0
        result[13] = if (cursor > 0) 1 else 0
        result[14] = if (cursor + 1 < rows) 1 else 0
        result[15] = above
        result[16] = below
        result[17] = upTable
        result[18] = if (cursor + 1 == rows && facts[21] != 0) footerTable else downTable
        result[19] = 999
        return true
    }

    private fun Long.fitsInt() = this >= Int.MIN_VALUE && this <= Int.MAX_VALUE

    fun exposed(y: Int, row: Int, top: Float, bottom: Float, closing: Boolean) =
        !closing && y >= top - .01f && y + row <= bottom + .01f

    // Each focus owner has three phases: release, repeat/modified press, first unmodified press.
    // Effects map to ChoiceWindow.key: delegate, consume, focus picker/footer, step up/down.
    private fun table(step: Int, fromFooter: Int = step, repeatFromFooter: Int = 1) =
        1 or (1 shl 3) or (step shl 6) or (1 shl 9) or (repeatFromFooter shl 12) or (fromFooter shl 15)

    private val upTable = table(step = 4, fromFooter = 2, repeatFromFooter = 2)
    private val downTable = table(step = 5)
    private val footerTable = table(step = 3)

    fun direction(table: Int, footerFocused: Boolean, down: Boolean, firstUnmodified: Boolean): Int {
        val phase = if (firstUnmodified) 2 else if (down) 1 else 0
        val slot = if (footerFocused) phase + 3 else phase
        return (table ushr (3 * slot)) and 7
    }
}

// Modified for MyMail from SmallThingz/native-ui-components 7344e44, Apache-2.0.
/** Kotlin UI owns dynamic color resolution and the selected surface preset. */
class NativeSemanticPalette private constructor(private val colors: NativeColorScheme) {
    val primary: Int get() = colors.primary
    val onPrimary: Int get() = colors.onPrimary
    val primaryContainer: Int get() = colors.primaryContainer
    val onPrimaryContainer: Int get() = colors.onPrimaryContainer
    val inversePrimary: Int get() = colors.inversePrimary
    val secondary: Int get() = colors.secondary
    val onSecondary: Int get() = colors.onSecondary
    val secondaryContainer: Int get() = colors.secondaryContainer
    val onSecondaryContainer: Int get() = colors.onSecondaryContainer
    val tertiary: Int get() = colors.tertiary
    val onTertiary: Int get() = colors.onTertiary
    val tertiaryContainer: Int get() = colors.tertiaryContainer
    val onTertiaryContainer: Int get() = colors.onTertiaryContainer
    val background: Int get() = colors.background
    val onBackground: Int get() = colors.onBackground
    val surface: Int get() = colors.surface
    val onSurface: Int get() = colors.onSurface
    val surfaceVariant: Int get() = colors.surfaceVariant
    val onSurfaceVariant: Int get() = colors.onSurfaceVariant
    val surfaceTint: Int get() = colors.surfaceTint
    val inverseSurface: Int get() = colors.inverseSurface
    val inverseOnSurface: Int get() = colors.inverseOnSurface
    val error: Int get() = colors.error
    val onError: Int get() = colors.onError
    val errorContainer: Int get() = colors.errorContainer
    val onErrorContainer: Int get() = colors.onErrorContainer
    val outline: Int get() = colors.outline
    val outlineVariant: Int get() = colors.outlineVariant
    val scrim: Int get() = colors.scrim
    val surfaceBright: Int get() = colors.surfaceBright
    val surfaceDim: Int get() = colors.surfaceDim
    val surfaceContainer: Int get() = colors.surfaceContainer
    val surfaceContainerHigh: Int get() = colors.surfaceContainerHigh
    val surfaceContainerHighest: Int get() = colors.surfaceContainerHighest
    val surfaceContainerLow: Int get() = colors.surfaceContainerLow
    val surfaceContainerLowest: Int get() = colors.surfaceContainerLowest
    val primaryFixed: Int get() = colors.primaryFixed
    val primaryFixedDim: Int get() = colors.primaryFixedDim
    val onPrimaryFixed: Int get() = colors.onPrimaryFixed
    val onPrimaryFixedVariant: Int get() = colors.onPrimaryFixedVariant
    val secondaryFixed: Int get() = colors.secondaryFixed
    val secondaryFixedDim: Int get() = colors.secondaryFixedDim
    val onSecondaryFixed: Int get() = colors.onSecondaryFixed
    val onSecondaryFixedVariant: Int get() = colors.onSecondaryFixedVariant
    val tertiaryFixed: Int get() = colors.tertiaryFixed
    val tertiaryFixedDim: Int get() = colors.tertiaryFixedDim
    val onTertiaryFixed: Int get() = colors.onTertiaryFixed
    val onTertiaryFixedVariant: Int get() = colors.onTertiaryFixedVariant
    val pageDisabledContent get() = midpoint(background, onSurfaceVariant)
    val settingsDisabledContent get() = midpoint(surfaceContainerHigh, onSurfaceVariant)
    val pageSelection get() = primaryContainer
    val settingsSelection get() = primary

    companion object {
        private fun midpoint(a: Int, b: Int) = (a or b) - (((a xor b) and 0xfefefefe.toInt()) ushr 1)

        @JvmStatic fun resolve(context: Context, dark: Boolean) =
            NativeSemanticPalette(NativeSurfaceMaterial.scheme(context, dark))
    }
}
