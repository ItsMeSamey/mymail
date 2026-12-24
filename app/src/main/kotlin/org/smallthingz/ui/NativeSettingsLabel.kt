// Modified for MyMail from SmallThingz/native-ui-components 7344e44, Apache-2.0.
package org.smallthingz.ui

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.Configuration
import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.style.LineHeightSpan
import android.util.TypedValue
import android.widget.TextView
import android.os.Build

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
