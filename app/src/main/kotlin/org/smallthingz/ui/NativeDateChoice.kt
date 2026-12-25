// Modified for MyMail from SmallThingz/native-ui-components 7344e44, Apache-2.0.
package org.smallthingz.ui

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Color
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.text.SpannableString
import android.text.Spanned
import android.text.style.LineHeightSpan
import android.util.TypedValue
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import kotlin.math.roundToInt
import smallthingz.ui.components.NativeColorScheme
import smallthingz.ui.components.NativeUiAppearance

/** One opening owns its staged cursor and may return a changed ordinal only once. */
class NativeDateChoice internal constructor(
    private val count: Int,
    private val selected: Int,
) : RetainedChoiceSession {
    private var cursor = selected.coerceAtLeast(0)
    private var staged = selected >= 0
    private var confirmKey: Int? = null
    private var dismissKey: Int? = null

    override fun event(input: Int, argument: Int): Int {
        if (cursor < 0) return -1
        when (input) {
            ChoiceInput.STEP -> browse((cursor + if (argument > 0) 1 else -1).coerceIn(0, count - 1))
            ChoiceInput.BROWSE -> browse(argument)
            ChoiceInput.CONFIRM -> if (argument in 0 until count) return finish(argument)
            ChoiceInput.DISMISS -> return dismiss()
            ChoiceInput.CANCEL -> return finish(null)
            ChoiceInput.ARM, ChoiceInput.RELEASE, ChoiceInput.KEY_CANCEL -> {
                if (argument !in 0..3) {
                    disarm()
                } else if (input == ChoiceInput.ARM) {
                    confirmKey = argument
                } else {
                    val matched = confirmKey == argument
                    confirmKey = null
                    if (matched && input == ChoiceInput.RELEASE) return finish(cursor)
                }
            }
            ChoiceInput.DISMISS_DOWN, ChoiceInput.DISMISS_UP, ChoiceInput.DISMISS_KEY_CANCEL -> {
                if (argument !in 0..1) {
                    disarm()
                } else if (input == ChoiceInput.DISMISS_DOWN) {
                    dismissKey = argument
                } else {
                    val matched = dismissKey == argument
                    dismissKey = null
                    if (matched && input == ChoiceInput.DISMISS_UP) {
                        return if (argument == 0) dismiss() else finish(null)
                    }
                }
            }
            else -> disarm()
        }
        return cursor
    }

    private fun browse(index: Int) {
        if (index !in 0 until count) return
        confirmKey = null
        // A missing selection starts at zero. Simply opening it must not select that row.
        if (index != cursor) {
            cursor = index
            staged = true
        }
    }

    private fun disarm() {
        confirmKey = null
        dismissKey = null
    }

    private fun dismiss() = finish(cursor.takeIf { staged })

    private fun finish(index: Int?): Int {
        cursor = -1
        return if (index == null || index == selected) -1 else -2 - index
    }

    override fun viewport(above: Int, below: Int): Long {
        if (cursor < 0) return 0L
        val rows = ChoiceViewport(count, cursor, above, below)
        return (rows.first.toLong() shl 32) or rows.visible.toLong()
    }

    companion object {
        @JvmStatic
        fun open(selected: Int): NativeDateChoice {
            check(selected in -1..2) { "Unable to open date format choices" }
            return NativeDateChoice(3, selected)
        }
    }
}

/** Complete rows on each side of the anchor, preserving the original finite order. */
internal class ChoiceViewport(count: Int, cursor: Int, above: Int, below: Int) {
    val first = cursor - above.coerceIn(0, cursor)
    val visible = cursor - first + 1 + below.coerceIn(0, count - 1 - cursor)
}

// Modified for MyMail from SmallThingz/native-ui-components 7344e44, Apache-2.0.
/** Read-only Settings labels. Android owns shaping, fallback, selection and accessibility text. */
class NativeSettingsLabel(
    context: Context,
    private val role: Role,
    private val lightThemeAttribute: Int,
) : TextView(context) {
    enum class Role(
        val sizeSp: Float,
        val lineSp: Float,
        val weight: Int,
        val ink: Int,
        val preserveOuterLeading: Boolean = false,
    ) {
        SECTION_TITLE(19f, 26f, 500, 1, true),
        EMPTY_STATE(14f, 20f, 400, 5),
        ACTION_TITLE(16f, 0f, 500, 1),
        ACTION_DETAIL(13f, 0f, 400, 5),
    }

    private var lineHeightPx = 0
    private var label: CharSequence = ""
    private var transition: ValueAnimator? = null
    private var targetInk = 0

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        isFocusable = false
        includeFontPadding = false
        if (role.lineSp > 0f) {
            isFallbackLineSpacing = true
            breakStrategy = android.text.Layout.BREAK_STRATEGY_SIMPLE
            hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NONE
        }
        textAlignment = TEXT_ALIGNMENT_VIEW_START
        updateMetrics()
        targetInk = resolveInk()
        setTextColor(targetInk)
    }

    private fun updateMetrics() {
        val config = resources.configuration
        val adjustment = if (Build.VERSION.SDK_INT >= 31 && config.fontWeightAdjustment != Configuration.FONT_WEIGHT_ADJUSTMENT_UNDEFINED)
            config.fontWeightAdjustment else 0
        typeface = Typeface.create(Typeface.DEFAULT, (role.weight + adjustment).coerceIn(1, 1000), false)
        val metrics = app.smallthings.email.core.ui.nativeui.mailTextMetrics(context, role.sizeSp, role.lineSp.takeIf { it > 0f } ?: role.sizeSp)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, metrics.fontSizePx)
        lineHeightPx = kotlin.math.ceil(metrics.lineHeightPx).toInt()
        bindText()
    }

    fun setLabel(value: CharSequence) {
        if (value is String && label is String && label == value) return
        label = value
        bindText()
    }

    private fun bindText() {
        if (label.isEmpty() || role.lineSp == 0f) {
            text = label
            return
        }
        val sized = SpannableString(label)
        val height = LineHeightSpan { value, start, end, _, _, fm ->
            val natural = fm.descent - fm.ascent
            if (natural > 0) {
                val extra = lineHeightPx - natural
                val ascentShare = if (role.preserveOuterLeading) 0.5 else -fm.ascent.toDouble() / natural
                val top = kotlin.math.floor(extra * ascentShare).toInt()
                if (start != 0 || role.preserveOuterLeading) fm.ascent -= top
                if (end != value.length || role.preserveOuterLeading) fm.descent += extra - top
            }
        }
        sized.setSpan(height, 0, sized.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        text = sized
    }

    private fun resolveInk() = NativeSurfaceMaterial.color(context, NativeSurfaceMaterial.isDark(context, lightThemeAttribute), role.ink)

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshAppearance()
    }

    internal fun refreshAppearance() {
        updateMetrics()
        val next = resolveInk()
        if (next == targetInk) return
        targetInk = next
        transition?.cancel()
        if (role == Role.SECTION_TITLE && isAttachedToWindow && ValueAnimator.areAnimatorsEnabled()) {
            transition = ValueAnimator.ofArgb(currentTextColor, next).apply {
                duration = 160
                interpolator = android.view.animation.PathInterpolator(0.4f, 0f, 0.2f, 1f)
                addUpdateListener { setTextColor(it.animatedValue as Int) }
                start()
            }
        } else setTextColor(next)
    }

    override fun onDetachedFromWindow() {
        transition?.cancel()
        transition = null
        setTextColor(targetInk)
        super.onDetachedFromWindow()
    }
}

// Modified for MyMail from SmallThingz/native-ui-components 7344e44, Apache-2.0.
/** Native action colors and a process-shared repeating material for Android Canvas adapters. */
object NativeSurfaceMaterial {
    const val NEUTRAL_FILL = 0
    const val NEUTRAL_INK = 1
    const val FILLED_FILL = 2
    const val FILLED_INK = 3
    const val DIVIDER = 4
    const val MUTED_INK = 5
    internal const val ERROR_FILL = 13
    internal const val ERROR_INK = 14

    internal const val PAGE_FILL = 6
    internal const val PAGE_INK = 7
    internal const val OUTLINE_VARIANT = 8
    internal const val TERTIARY = 9
    const val OUTLINE = 10
    const val TONAL_FILL = 11
    const val TONAL_INK = 12

    private data class WindowColors(val configuration: Configuration, val dark: Boolean, val scheme: NativeColorScheme)
    private val windows = java.util.WeakHashMap<Context, WindowColors>()

    internal fun scheme(context: Context, dark: Boolean): NativeColorScheme = synchronized(windows) {
        val config = context.resources.configuration
        windows[context]?.takeIf { it.dark == dark && it.configuration == config }?.scheme
            ?: NativeUiAppearance.Default.resolveColorScheme(context, dark).also {
                windows[context] = WindowColors(Configuration(config), dark, it)
            }
    }

    private val grain by lazy {
        val side = 128
        val pixels = IntArray(side * side)
        fillGrainStrip(0x52455642, pixels)
        val tile = Bitmap.createBitmap(pixels, side, side, Bitmap.Config.ARGB_8888)
        BitmapShader(tile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
    }

    /** Immutable shared shader. Anchor and scale it through the drawing Canvas. */
    @JvmStatic fun grainShader(): BitmapShader = grain
    @JvmStatic fun foregroundGrainAlpha(dark: Boolean): Int = if (dark) 128 else 51
    /** A host may provide its explicit light/dark theme attribute, e.g. AppCompat's isLightTheme. */
    @JvmStatic fun isDark(context: Context, lightThemeAttribute: Int): Boolean {
        if (lightThemeAttribute != android.R.attr.isLightTheme) {
            val value = TypedValue()
            if (context.theme.resolveAttribute(lightThemeAttribute, value, true) &&
                value.type == TypedValue.TYPE_INT_BOOLEAN) return value.data == 0
        }
        return isDark(context)
    }

    @JvmStatic fun isDark(context: Context): Boolean {
        val value = TypedValue()
        if (context.theme.resolveAttribute(android.R.attr.isLightTheme, value, true) &&
            value.type == TypedValue.TYPE_INT_BOOLEAN) return value.data == 0
        return context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    }

    @JvmStatic fun color(context: Context, dark: Boolean, role: Int): Int = with(scheme(context, dark)) {
        when (role) {
            NEUTRAL_FILL -> field
            NEUTRAL_INK -> onSurface
            FILLED_FILL -> primary
            FILLED_INK -> onPrimary
            DIVIDER -> border
            MUTED_INK -> onSurfaceVariant
            PAGE_FILL -> background
            PAGE_INK -> onBackground
            OUTLINE_VARIANT -> outlineVariant
            TERTIARY -> tertiary
            OUTLINE -> outline
            TONAL_FILL -> secondaryContainer
            TONAL_INK -> onSecondaryContainer
            ERROR_FILL -> errorContainer
            ERROR_INK -> onErrorContainer
            else -> Color.TRANSPARENT
        }
    }

    data class TextMetrics(val sizePx: Float, val lineHeightPxF: Float) {
        val lineHeightPx: Int get() = lineHeightPxF.roundToInt()
    }

    /** Resolve when density or font scale changes, then share the result among all visible rows. */
    @JvmStatic fun textMetrics(context: Context, sizeSp: Float, lineSp: Float): TextMetrics {
        val metrics = app.smallthings.email.core.ui.nativeui.mailTextMetrics(context, sizeSp, lineSp)
        return TextMetrics(metrics.fontSizePx, metrics.lineHeightPx)
    }

    internal fun fillGrainStrip(state: Int, pixels: IntArray): Int {
        var seed = state
        for (i in pixels.indices) {
            seed = seed xor (seed shl 13)
            seed = seed xor (seed ushr 17)
            seed = seed xor (seed shl 5)
            val sample = (seed ushr 1) % 26
            pixels[i] = ((5 + sample % 13) shl 24) or (if (sample < 13) 0 else 0xffffff)
        }
        return seed
    }

    fun pageColor(context: Context, dark: Boolean): Int = color(context, dark, PAGE_FILL)
    internal fun pageGrainAlpha(dark: Boolean): Int = if (dark) 255 else 56

    /** Check the full range of painted grain, including both rounding extremes. */
    @JvmStatic fun pageInk(background: Int, grainAlpha: Int, preferred: Int): Long {
        if (Color.alpha(background) != 255) return preferred.toLong() and 0xffffffffL
        val alpha = (17 * grainAlpha.coerceIn(0, 255) + 254) / 255
        var low = Color.BLACK
        var high = Color.BLACK
        for (shift in 0..16 step 8) {
            val fill = ((background ushr shift) and 255) * (255 - alpha)
            low = low or ((fill / 255) shl shift)
            high = high or (((fill + 255 * alpha + 254) / 255) shl shift)
        }
        val lo = ColorUtils.calculateLuminance(low) + .05
        val hi = ColorUtils.calculateLuminance(high) + .05
        val ink = ColorUtils.calculateLuminance(preferred) + .05
        val foreground = when {
            Color.alpha(preferred) != 255 || lo / ink >= 4.5 || ink / hi >= 4.5 -> preferred
            lo / .05 >= 1.05 / hi -> Color.BLACK
            else -> Color.WHITE
        }
        return (high.toLong() shl 32) or (foreground.toLong() and 0xffffffffL)
    }

}

/** An immutable snapshot for generated content, links and transparent reader pages. */
data class NativeReaderPalette(
    val background: Int,
    val onBackground: Int,
    val onSurface: Int,
    val onSurfaceVariant: Int,
    val outlineVariant: Int,
    val primary: Int,
    val tertiary: Int,
    val pageGrainAlpha: Int,
) {
    /** High word is the brightest painted sample. Low word is the accessible foreground. */
    fun pageInk(): Long = NativeSurfaceMaterial.pageInk(background, pageGrainAlpha, onSurface)

    companion object {
        fun resolve(context: Context, dark: Boolean): NativeReaderPalette {
            val material = NativeSurfaceMaterial
            fun role(id: Int) = material.color(context, dark, id)
            return NativeReaderPalette(
                role(material.PAGE_FILL), role(material.PAGE_INK), role(material.NEUTRAL_INK),
                role(material.MUTED_INK), role(material.OUTLINE_VARIANT), role(material.FILLED_FILL),
                role(material.TERTIARY), material.pageGrainAlpha(dark),
            )
        }
    }
}
