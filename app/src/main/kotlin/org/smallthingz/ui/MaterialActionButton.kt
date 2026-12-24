// Modified for MyMail from SmallThingz/native-ui-components 7344e44, Apache-2.0.
package org.smallthingz.ui

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.RippleDrawable
import android.text.Layout
import android.text.SpannableString
import android.text.Spanned
import android.text.style.LineHeightSpan
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.graphics.Outline
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import smallthingz.ui.animation.view.ViewColorTransition
import smallthingz.ui.geometry.roundedGroupContains
import smallthingz.ui.interaction.view.NativeClickBinding
import smallthingz.ui.interaction.view.NativeClickEnvironment
import smallthingz.ui.interaction.view.NativeClickIndication
import smallthingz.ui.interaction.view.NativePressToken
import smallthingz.ui.interaction.view.NativeStateToken
import smallthingz.ui.interaction.view.ViewClickController
import smallthingz.ui.interaction.view.isNativeClickActivationKey
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/** Android supplies shaped text, accessibility, and the system ripple for the shared native button. */
open class MaterialActionButton(
    context: Context,
    val role: Role,
    private var onActivate: () -> Unit,
) : ViewGroup(context), AutoCloseable {
    enum class Role { FILLED, TEXT, NEUTRAL_TEXT, FOOTER_BACK, FOOTER_CONTINUE, TONAL, STATUS_TEXT }

    private val filled get() = role == Role.FILLED || role == Role.FOOTER_CONTINUE
    private val hasContainer get() = filled || role == Role.TONAL
    private val assigned get() = role == Role.FOOTER_BACK || role == Role.FOOTER_CONTINUE
    private val density get() = resources.displayMetrics.density
    private fun dp(value: Int) = (value * density).roundToInt()
    private val text = MaterialButtonCaption(context)
    var label: CharSequence = ""
        private set
    private var labelDensity = 0f
    private var labelScale = 0f
    private var labelWeight = 0
    private var labelHeight = 0
    private val fingerBounds = RectF()
    private val bounds = RectF()
    private val shape = Path()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ripple = RippleDrawable(ColorStateList.valueOf(Color.TRANSPARENT), null, null)
    private var closed = false
    private var ready = false
    private var bound = false
    private var dark = NativeSurfaceMaterial.isDark(context)
    private var statusInk: Int? = null
    private var fill = Color.TRANSPARENT
    private var ink = Color.BLACK
    private var targetFill = Color.TRANSPARENT
    private var targetInk = Color.BLACK
    private var ripplePrimary = Color.BLACK
    private var lastRippleColor: Int? = null
    private val palette = ViewColorTransition(this, intArrayOf(fill, ink), ::publishPalette)
    private var radius = 0f
    private val presses = mutableSetOf<NativePressToken>()
    private val clicks = ViewClickController(this, object : NativeClickEnvironment {
        override val minimumTouchWidthPx get() = dp(48).toFloat()
        override val minimumTouchHeightPx get() = minimumTouchWidthPx
        override fun isWithinStandaloneFingerTarget(x: Float, y: Float) = fingerBounds.contains(x, y)
        override fun interestedParent(event: MotionEvent) = false
        override fun longPressOwnershipChanged(owns: Boolean) = Unit

        override fun admitDown(event: MotionEvent): Boolean {
            val x = event.x
            val y = event.y
            if (x < 0 || x >= width || y < 0 || y >= height) return false
            if (event.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER) {
                if (!fingerBounds.contains(x, y)) return false
                if (fingerBounds.width() > bounds.width() || fingerBounds.height() > bounds.height()) return true
            }
            return roundedGroupContains(bounds.width(), bounds.height(), density, radius / density, x - bounds.left, y - bounds.top)
        }
    }, object : NativeClickIndication {
        override fun press(token: NativePressToken) {
            presses.add(token)
            ripple.setHotspot(token.x, token.y)
            updatePress()
        }

        override fun release(token: NativePressToken) {
            presses.remove(token)
            updatePress()
        }

        override fun cancel(token: NativePressToken) = release(token)
        override fun stateEnter(token: NativeStateToken) = Unit
        override fun stateExit(token: NativeStateToken) = Unit
    })

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(ripple.bounds, radius)
            }
        }
        isClickable = true
        isFocusable = true
        setWillNotDraw(false)
        addView(text)
        ripple.callback = this
        ready = true
        refreshPaint()
    }

    fun bind(value: CharSequence, enabled: Boolean, darkTheme: Boolean) {
        if (closed) return
        val sameLabel = bound && value is String && value == label
        val themeChanged = dark != darkTheme
        if (sameLabel && !themeChanged && isEnabled == enabled) return
        bound = true
        dark = darkTheme
        if (!sameLabel) {
            bindLabel(value)
            contentDescription = value
        }
        if (isEnabled != enabled) isEnabled = enabled
        else if (themeChanged) refreshPaint()
    }

    private fun bindLabel(value: CharSequence) {
        val config = resources.configuration
        val adjustment = if (Build.VERSION.SDK_INT >= 31 &&
            config.fontWeightAdjustment != Configuration.FONT_WEIGHT_ADJUSTMENT_UNDEFINED) config.fontWeightAdjustment else 0
        val weight = ((if (role == Role.STATUS_TEXT) 500 else 600) + adjustment).coerceIn(1, 1000)
        val changed = labelDensity != density || labelScale != config.fontScale || labelWeight != weight
        if (!changed && value is String && label == value) return
        if (changed) {
            val metrics = NativeSurfaceMaterial.textMetrics(context, 14f, 20f)
            text.paint.typeface = if (Build.VERSION.SDK_INT >= 28) Typeface.create(Typeface.DEFAULT, weight, false)
                else Typeface.create("sans-serif-medium", Typeface.NORMAL)
            text.paint.density = density
            text.paint.textSize = metrics.sizePx
            labelHeight = ceil(metrics.lineHeightPxF).toInt()
            labelDensity = density
            labelScale = config.fontScale
            labelWeight = weight
        }
        label = when (value) {
            is String -> value
            is Spanned -> android.text.SpannedString(value)
            else -> value.toString()
        }
        if (value.isEmpty()) {
            text.bind(value)
            return
        }
        val sized = SpannableString(value)
        val height = LineHeightSpan { _, _, _, _, _, fm ->
            val extra = labelHeight - (fm.descent - fm.ascent)
            val above = floor(extra / 2.0).toInt()
            fm.ascent -= above
            fm.descent += extra - above
        }
        sized.setSpan(height, 0, sized.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        text.bind(sized)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        text.paint.textLocales = newConfig.locales
        text.bind(text.text)
        bindLabel(label)
        val icon = text.leading
        if (icon != null) setLeadingIcon(icon) else refreshPaint()
        requestLayout()
    }

    fun bind(value: CharSequence, enabled: Boolean, darkTheme: Boolean, onClick: () -> Unit) {
        onActivate = onClick
        bind(value, enabled, darkTheme)
    }

    fun bindStatus(value: CharSequence, darkTheme: Boolean, foreground: Int) {
        require(role == Role.STATUS_TEXT)
        val changed = statusInk != foreground
        statusInk = foreground
        bind(value, true, darkTheme)
        if (changed) refreshPaint()
    }

    fun setLeadingIcon(icon: Drawable?) {
        val drawable = icon?.mutate()
        val side = dp(if (role == Role.STATUS_TEXT) 16 else 19)
        drawable?.setBounds(0, 0, side, side)
        text.setIcon(drawable, dp(if (role == Role.STATUS_TEXT) 8 else 7))
        refreshPaint()
        requestLayout()
    }

    private fun color(role: Int) = NativeSurfaceMaterial.color(context, dark, role)
    private fun alpha(color: Int, fraction: Float) =
        (color and 0xffffff) or ((Color.alpha(color) * fraction).roundToInt() shl 24)

    private var elevationTarget = 0f
    private fun updateElevation() {
        val target = if (filled && isEnabled && isHovered && !isPressed && !isFocused) density else 0f
        if (target == elevationTarget) return
        elevationTarget = target
        animate().cancel()
        if (isAttachedToWindow && ValueAnimator.areAnimatorsEnabled()) {
            animate().z(target).setDuration(120).start()
        } else z = target
    }

    private fun refreshPaint() {
        val neutral = color(NativeSurfaceMaterial.NEUTRAL_INK)
        val primary = color(NativeSurfaceMaterial.FILLED_FILL)
        targetFill = when {
            !hasContainer -> Color.TRANSPARENT
            isEnabled && role == Role.TONAL -> color(NativeSurfaceMaterial.TONAL_FILL)
            isEnabled -> primary
            else -> alpha(neutral, if (assigned) .10f else .12f)
        }
        targetInk = when {
            role == Role.STATUS_TEXT && statusInk != null -> requireNotNull(statusInk)
            !isEnabled -> alpha(if (assigned) color(NativeSurfaceMaterial.MUTED_INK) else neutral, .38f)
            role == Role.TONAL -> color(NativeSurfaceMaterial.TONAL_INK)
            role == Role.STATUS_TEXT -> statusInk ?: neutral
            filled -> color(NativeSurfaceMaterial.FILLED_INK)
            role == Role.NEUTRAL_TEXT -> neutral
            else -> primary
        }
        if (hasContainer && Color.alpha(targetFill) == 255 && Color.alpha(targetInk) == 255) {
            targetInk = NativeSurfaceMaterial.pageInk(targetFill, NativeSurfaceMaterial.foregroundGrainAlpha(dark), targetInk).toInt()
        }
        ripplePrimary = primary
        samplePalette()
        updateElevation()
    }

    private fun samplePalette() {
        if (closed) return
        if (windowVisibility == VISIBLE && isShown) palette.retarget(targetFill, targetInk)
        else palette.snap(targetFill, targetInk)
        // The ripple primary can change without a change to either animated color.
        publishPalette()
    }

    private fun publishPalette() {
        fill = palette.color(0)
        val sampledInk = palette.color(1)
        // An opaque status color belongs to its surface. Keep it readable while an interrupted
        // transition from translucent ink is still settling.
        ink = if (role == Role.STATUS_TEXT && Color.alpha(targetInk) == 255 && Color.alpha(sampledInk) < 255) {
            targetInk
        } else sampledInk
        text.setInk(ink)
        val rippleColor = alpha(if (hasContainer || role == Role.STATUS_TEXT) ink else ripplePrimary, .14f)
        if (lastRippleColor != rippleColor) {
            ripple.setColor(ColorStateList.valueOf(rippleColor))
            lastRippleColor = rippleColor
        }
        invalidate()
    }

    private var compactHorizontalPadding = false

    fun setCompactHorizontalPadding(compact: Boolean) {
        if (compactHorizontalPadding == compact) return
        compactHorizontalPadding = compact
        requestLayout()
    }

    private fun horizontalPadding() = dp(if (hasContainer && !compactHorizontalPadding) 24 else 12)

    fun preferredWidth(): Int = (text.desiredWidth() + 2 * horizontalPadding()).coerceAtLeast(dp(58))

    fun intrinsicHeight(width: Int): Int {
        measure(MeasureSpec.makeMeasureSpec(width.coerceAtLeast(0), MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        return measuredHeight
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val widthSpec = widthMeasureSpec
        val heightSpec = heightMeasureSpec
        val horizontal = horizontalPadding()
        text.measure(getChildMeasureSpec(widthSpec, 2 * horizontal, LayoutParams.WRAP_CONTENT),
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        fun extent(wanted: Int, spec: Int): Int = when (MeasureSpec.getMode(spec)) {
            MeasureSpec.EXACTLY -> if (assigned) MeasureSpec.getSize(spec) else minOf(wanted, MeasureSpec.getSize(spec))
            MeasureSpec.AT_MOST -> minOf(wanted, MeasureSpec.getSize(spec))
            else -> wanted
        }
        val surfaceWidth = extent(maxOf(dp(58), text.measuredWidth + 2 * horizontal), widthSpec)
        val surfaceHeight = extent(maxOf(dp(40), text.measuredHeight + 2 * dp(8)), heightSpec)
        val minimum = dp(48)
        val wrapperWidth = resolveSize(maxOf(minimum, surfaceWidth), widthSpec)
        val wrapperHeight = resolveSize(maxOf(minimum, surfaceHeight), heightSpec)
        setMeasuredDimension(wrapperWidth, wrapperHeight)

        // Exact parent sizes constrain the wrapper. Only assigned footer roles fill it.
        fun center(rect: RectF, w: Int, h: Int): Boolean {
            val left = ((wrapperWidth - w) * .5f).roundToInt().toFloat()
            val top = ((wrapperHeight - h) * .5f).roundToInt().toFloat()
            if (rect.left == left && rect.top == top && rect.right == left + w && rect.bottom == top + h) return false
            rect.set(left, top, left + w, top + h)
            return true
        }
        center(fingerBounds, minOf(wrapperWidth, maxOf(minimum, surfaceWidth)),
            minOf(wrapperHeight, maxOf(minimum, surfaceHeight)))
        if (!center(bounds, surfaceWidth, surfaceHeight)) return
        radius = surfaceHeight / 2f
        shape.reset()
        shape.addRoundRect(bounds, radius, radius, Path.Direction.CW)
        ripple.setBounds(bounds.left.toInt(), bounds.top.toInt(), bounds.right.toInt(), bounds.bottom.toInt())
        invalidateOutline()
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val x = (bounds.centerX() - text.measuredWidth / 2f).roundToInt()
        val y = (bounds.centerY() - text.measuredHeight / 2f).roundToInt()
        text.layout(x, y, x + text.measuredWidth, y + text.measuredHeight)
    }

    override fun onDraw(canvas: Canvas) {
        paint.color = fill
        canvas.drawRoundRect(bounds, radius, radius, paint)
        if (hasContainer && Color.alpha(fill) > 0) {
            paint.color = Color.WHITE
            paint.shader = NativeSurfaceMaterial.grainShader()
            paint.alpha = (NativeSurfaceMaterial.foregroundGrainAlpha(dark) * Color.alpha(fill) / 255f).roundToInt()
            canvas.drawRoundRect(bounds, radius, radius, paint)
            paint.shader = null
        }
        if (isEnabled && isFocused && hasWindowFocus()) {
            paint.style = Paint.Style.STROKE
            paint.color = ink
            paint.strokeWidth = dp(2).toFloat()
            canvas.drawRoundRect(bounds, radius, radius, paint)
            paint.style = Paint.Style.FILL
        }
        canvas.save()
        canvas.clipPath(shape)
        ripple.draw(canvas)
        canvas.restore()
    }

    override fun verifyDrawable(who: Drawable) = who === ripple || super.verifyDrawable(who)

    private fun updatePress() {
        isPressed = presses.isNotEmpty()
        updateElevation()
        ripple.state = drawableState
        if (!ValueAnimator.areAnimatorsEnabled()) ripple.jumpToCurrentState()
    }

    private fun bindInput() {
        clicks.bind(NativeClickBinding(this, isEnabled, onClick = { performClick() }))
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (closed) return false
        val moving = when (event.actionMasked) {
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> true
            else -> false
        }
        // Stylus and mouse move admission follows the painted surface, even in a wider wrapper.
        val outside = moving && (0 until event.pointerCount).any { index ->
            event.getToolType(index) != MotionEvent.TOOL_TYPE_FINGER &&
                (event.getX(index) < bounds.left || event.getX(index) > bounds.right ||
                    event.getY(index) < bounds.top || event.getY(index) > bounds.bottom)
        }
        return clicks.touch(event, consumedByOther = outside)
    }

    override fun onHoverEvent(sample: MotionEvent): Boolean {
        clicks.hover(sample)
        val handled = super.onHoverEvent(sample)
        updateElevation()
        ripple.state = drawableState
        return handled
    }

    override fun onKeyDown(keyCode: Int, e: KeyEvent) =
        if (isNativeClickActivationKey(keyCode)) clicks.key(e) else super.onKeyDown(keyCode, e)

    override fun onKeyUp(keyCode: Int, e: KeyEvent) =
        if (isNativeClickActivationKey(keyCode)) clicks.key(e) else super.onKeyUp(keyCode, e)

    override fun performClick(): Boolean {
        if (closed || !isEnabled || !isAttachedToWindow || !isShown) return false
        super.performClick()
        onActivate()
        return true
    }

    override fun setEnabled(enabled: Boolean) {
        val changed = isEnabled != enabled
        super.setEnabled(enabled && !closed)
        if (ready && changed) {
            isFocusable = isEnabled
            refreshPaint()
            if (isAttachedToWindow && !closed) bindInput()
        }
    }
    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (!hasWindowFocus) cancelInput()
        invalidate()
    }
    override fun onFocusChanged(gain: Boolean, direction: Int, old: android.graphics.Rect?) {
        super.onFocusChanged(gain, direction, old)
        if (ready) {
            clicks.focusChanged(gain)
            updateElevation()
        }
        invalidate()
    }
    fun cancelInput() {
        if (!ready || closed) return
        // Retire queued ripple callbacks as well as the active gesture before reuse.
        clicks.bind(null)
        if (isAttachedToWindow) bindInput()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (ready && !isVisible && !closed) {
            cancelInput()
            palette.snap(targetFill, targetInk)
        }
    }
    override fun onCancelPendingInputEvents() { super.onCancelPendingInputEvents(); cancelInput() }
    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.Button"
        info.contentDescription = contentDescription
    }
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (closed) return
        clicks.attached()
        bindInput()
        samplePalette()
    }

    private fun release() {
        clicks.detached()
        animate().cancel()
        elevationTarget = 0f
        z = 0f
        isPressed = false
        ripple.state = drawableState
        ripple.jumpToCurrentState()
    }

    override fun onDetachedFromWindow() {
        release()
        super.onDetachedFromWindow()
    }

    override fun close() {
        if (closed) return
        closed = true
        release()
        palette.close()
        isEnabled = false
    }
}

/** Buttons expose one accessibility node and need only Android's shaped, read-only layout. */
internal class MaterialButtonCaption(context: Context) : View(context) {
    val paint = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        hinting = Paint.HINTING_ON
        density = resources.displayMetrics.density
        textLocales = resources.configuration.locales
        letterSpacing = .00714f
    }
    var text: CharSequence = ""
        private set
    var leading: Drawable? = null
        private set
    private var gap = 0
    private var desired = -1
    private var paragraph: android.text.StaticLayout? = null
    val lineCount get() = paragraph?.lineCount ?: 0

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun bind(value: CharSequence) {
        text = value
        desired = -1
        paragraph = null
        requestLayout()
        invalidate()
    }

    fun setIcon(icon: Drawable?, spacing: Int) {
        leading?.callback = null
        leading = icon
        icon?.callback = this
        icon?.setTint(paint.color)
        gap = if (icon == null) 0 else spacing
        paragraph = null
        requestLayout()
        invalidate()
    }

    fun setInk(value: Int) {
        if (paint.color == value) return
        paint.color = value
        leading?.setTint(value)
        invalidate()
    }

    private fun leadingWidth() = leading?.bounds?.width()?.plus(gap) ?: 0
    fun desiredWidth(): Int {
        if (desired < 0) desired = ceil(Layout.getDesiredWidth(text, paint).toDouble()).toInt()
        return desired + leadingWidth()
    }

    override fun onRtlPropertiesChanged(layoutDirection: Int) {
        super.onRtlPropertiesChanged(layoutDirection)
        paragraph = null
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = View.resolveSize(desiredWidth(), widthMeasureSpec)
        val available = (width - leadingWidth()).coerceAtLeast(0)
        val layout = paragraph?.takeIf { it.width == available } ?: android.text.StaticLayout.Builder
            .obtain(text, 0, text.length, paint, available)
            .setTextDirection(if (layoutDirection == LAYOUT_DIRECTION_RTL)
                android.text.TextDirectionHeuristics.FIRSTSTRONG_RTL else android.text.TextDirectionHeuristics.FIRSTSTRONG_LTR)
            .setIncludePad(false)
            .setUseLineSpacingFromFallbacks(true)
            .setBreakStrategy(Layout.BREAK_STRATEGY_HIGH_QUALITY)
            .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
            .build().also { paragraph = it }
        val height = maxOf(layout.height, leading?.bounds?.height() ?: 0)
        setMeasuredDimension(width, View.resolveSize(height, heightMeasureSpec))
    }

    override fun getBaseline() = paragraph?.let { (height - it.height) / 2 + it.getLineBaseline(0) } ?: -1
    override fun verifyDrawable(who: Drawable) = who === leading || super.verifyDrawable(who)

    override fun onDraw(canvas: Canvas) {
        val layout = paragraph ?: return
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        leading?.let {
            val save = canvas.save()
            canvas.translate(if (rtl) (width - it.bounds.width()).toFloat() else 0f,
                ((height - it.bounds.height()) / 2f).roundToInt().toFloat())
            it.draw(canvas)
            canvas.restoreToCount(save)
        }
        val save = canvas.save()
        canvas.translate(if (rtl) 0f else leadingWidth().toFloat(), ((height - layout.height) / 2f).roundToInt().toFloat())
        layout.draw(canvas)
        canvas.restoreToCount(save)
    }
}
