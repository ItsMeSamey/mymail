package app.smallthings.email.core.ui.nativeui

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.text.Layout
import android.text.SpannableString
import android.text.Spanned
import android.text.style.LineHeightSpan
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView.BufferType
import androidx.annotation.StringRes
import androidx.emoji2.text.EmojiCompat
import app.smallthings.email.android.R
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import kotlin.math.ceil
import org.smallthingz.ui.MaterialActionButton
import org.smallthingz.ui.NativeRichTextView
import org.smallthingz.ui.NativeSemanticPalette
import smallthingz.ui.text.NativeEditorTextMetrics
import smallthingz.ui.text.NativeTypographyMetrics
import smallthingz.ui.text.resolveEditorMetrics
import smallthingz.ui.unit.Density

/** Mail's authored paragraph styles, using the Kotlin UI font scaling on every API level. */
internal enum class MailParagraphRole(val appearance: Int, val weight: Int = 400, val trackingSp: Float = 0f) {
    TITLE_LARGE(R.style.TextAppearance_Email_TitleLarge),
    SUBJECT(R.style.TextAppearance_Email_TitleLarge, 700),
    TITLE_MEDIUM(R.style.TextAppearance_Email_TitleMedium, 500),
    TITLE_SMALL(R.style.TextAppearance_Email_TitleSmall, 500, 0.1f),
    LABEL_LARGE(R.style.TextAppearance_Email_LabelLarge, 600, 0.1f),
    BODY_SMALL(R.style.TextAppearance_Email_BodySmall),
    BODY_MEDIUM(R.style.TextAppearance_Email_BodyMedium),
    BANNER_BODY(R.style.TextAppearance_Email_BodyMedium, trackingSp = 0.25f),
    BODY_LARGE(R.style.TextAppearance_Email_BodyLarge),
}

internal fun mailTextMetrics(
    context: Context,
    sizeSp: Float,
    lineSp: Float,
    weight: Int = 400,
    trackingSp: Float = 0f,
): NativeEditorTextMetrics =
    NativeTypographyMetrics(sizeSp, lineSp, weight, trackingSp).resolveEditorMetrics(Density(context))

internal fun MailParagraphRole.metrics(context: Context, customSp: Int = 0): NativeEditorTextMetrics {
    val attrs = context.obtainStyledAttributes(appearance,
        intArrayOf(android.R.attr.textSize, android.R.attr.lineHeight))
    val sizeSp: Float
    val heightSp: Float
    try {
        sizeSp = TypedValue.complexToFloat(attrs.peekValue(0).data)
        heightSp = TypedValue.complexToFloat(attrs.peekValue(1).data)
    } finally {
        attrs.recycle()
    }
    val size = if (customSp > 0) customSp.toFloat() else sizeSp
    val height = if (customSp > 0) heightSp * size / sizeSp else heightSp
    return mailTextMetrics(context, size, height, weight, trackingSp)
}

internal fun Context.mailParagraphColors(): NativeSemanticPalette =
    nativeSemanticPalette()

internal open class MailParagraph(
    context: Context,
    private val role: MailParagraphRole,
    ink: Int,
) : NativeRichTextView(context) {
    private var paragraphLeading: ParagraphLeading? = null
    private var pendingEmoji: EmojiCompat? = null
    private val refreshEmoji = object : EmojiCompat.InitCallback() {
        override fun onInitialized() {
            stopObservingEmoji()
            if (isAttachedToWindow) refreshLoadedEmoji()
        }
        override fun onFailed(error: Throwable?) = stopObservingEmoji()
    }

    private class ParagraphLeading(
        val height: Int,
        private val primaryAscent: Int,
        private val primaryDescent: Int,
        private val centered: Boolean,
    ) : LineHeightSpan {
        private var firstAscent = 0
        private var firstDescent = 0

        private fun bottomLeading(ascent: Int, descent: Int): Int {
            val naturalHeight = descent - ascent
            if (naturalHeight <= 0) return 0
            val extra = height - naturalHeight
            val ascentFraction = -ascent.toFloat() / naturalHeight
            return ceil(extra * if (extra > 0) 1f - ascentFraction else ascentFraction).toInt()
        }

        override fun chooseHeight(value: CharSequence, start: Int, end: Int, spanStart: Int,
                current: Int, fm: Paint.FontMetricsInt) {
            if (start == 0) {
                firstAscent = fm.ascent
                firstDescent = fm.descent
            }
            val trailingBreak = end == value.length && start < end && value[end - 1] == '\n'
            if (centered) {
                val top = Math.floorDiv(height - (firstDescent - firstAscent), 2)
                fm.ascent = firstAscent - top
                fm.descent = fm.ascent + height
                if (trailingBreak) {
                    fm.descent += Math.floorDiv(height - (primaryDescent - primaryAscent), 2)
                }
                return
            }
            // A fallback font can grow a run without changing the authored baseline distance.
            fm.ascent = firstAscent
            val finalLine = end == value.length && (start == end || value.lastOrNull() != '\n')
            // StaticLayout leaves the final empty line in the primary font. Carry the
            // difference in proportional leading on its preceding (painted) line.
            val fallbackLeading = if (trailingBreak) {
                firstDescent - firstAscent - (primaryDescent - primaryAscent) +
                    bottomLeading(firstAscent, firstDescent) - bottomLeading(primaryAscent, primaryDescent)
            } else 0
            fm.descent = if (finalLine) firstDescent else firstAscent + height + fallbackLeading
        }
    }

    private var lastPlainText: String? = null

    fun setPlainText(value: String) {
        if (value == lastPlainText) return
        text = value
        lastPlainText = value
    }

    override fun setText(value: CharSequence?, type: BufferType?) {
        lastPlainText = null
        val line = paragraphLeading
        if (line == null || value.isNullOrEmpty()) {
            super.setText(value, type)
        } else {
            val emoji = if (EmojiCompat.isConfigured()) EmojiCompat.get() else null
            val displayed = if (emoji?.loadState == EmojiCompat.LOAD_STATE_SUCCEEDED) emoji.process(value) ?: value else value
            val styled = SpannableString(displayed)
            styled.getSpans(0, styled.length, ParagraphLeading::class.java).forEach(styled::removeSpan)
            styled.setSpan(line, 0, styled.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
            super.setText(styled, type)
        }
    }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        isFocusable = false
        paint.isSubpixelText = false
        paint.isLinearText = false
        paint.hinting = Paint.HINTING_ON
        includeFontPadding = false
        isFallbackLineSpacing = true
        breakStrategy = Layout.BREAK_STRATEGY_SIMPLE
        hyphenationFrequency = Layout.HYPHENATION_FREQUENCY_NONE
        textAlignment = TEXT_ALIGNMENT_VIEW_START
        applyRole()
        setTextColor(ink)
    }

    private fun applyRole() {
        val adjustment = if (Build.VERSION.SDK_INT >= 31) resources.configuration.fontWeightAdjustment
            .takeUnless { it == Configuration.FONT_WEIGHT_ADJUSTMENT_UNDEFINED } ?: 0 else 0
        typeface = Typeface.create(Typeface.DEFAULT, (role.weight + adjustment).coerceIn(1, 1000), false)
        val metrics = role.metrics(context)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, metrics.fontSizePx)
        letterSpacing = metrics.letterSpacingEm
        val font = paint.fontMetricsInt
        paragraphLeading = ParagraphLeading(ceil(metrics.lineHeightPx).toInt(),
            font.ascent, font.descent, role == MailParagraphRole.TITLE_SMALL)
        if (!text.isNullOrEmpty()) setTextKeepState(text)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        if (role != MailParagraphRole.TITLE_SMALL || text.lastOrNull() != '\n') return
        val lines = layout ?: return
        val last = lines.lineCount - 1
        if (last <= 0 || lines.getLineStart(last) != lines.getLineEnd(last)) return
        val fullLine = paragraphLeading?.height ?: return
        val font = paint.fontMetricsInt
        val leading = fullLine - (font.descent - font.ascent)
        val after = leading - Math.floorDiv(leading, 2)
        setMeasuredDimension(measuredWidthAndState, resolveSizeAndState(measuredHeight + after, heightMeasureSpec, 0))
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!EmojiCompat.isConfigured()) return
        val emoji = EmojiCompat.get()
        when (emoji.loadState) {
            EmojiCompat.LOAD_STATE_SUCCEEDED -> refreshLoadedEmoji()
            EmojiCompat.LOAD_STATE_DEFAULT, EmojiCompat.LOAD_STATE_LOADING -> {
                pendingEmoji = emoji
                emoji.registerInitCallback(refreshEmoji)
            }
        }
    }

    private fun refreshLoadedEmoji() {
        val current = text
        val processed = EmojiCompat.get().process(current) ?: return
        if (processed !== current) setTextKeepState(processed)
    }

    private fun stopObservingEmoji() {
        pendingEmoji?.unregisterInitCallback(refreshEmoji)
        pendingEmoji = null
    }

    override fun onDetachedFromWindow() {
        stopObservingEmoji()
        super.onDetachedFromWindow()
    }

    override fun onRtlPropertiesChanged(layoutDirection: Int) {
        super.onRtlPropertiesChanged(layoutDirection)
        val baseDirection = if (layoutDirection == LAYOUT_DIRECTION_RTL) TEXT_DIRECTION_RTL else TEXT_DIRECTION_LTR
        if (textDirection != baseDirection) textDirection = baseDirection
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyRole()
    }
}

/** XML entry point for the shared native action, retaining the ordinary View click owner. */
class NativeXmlButton @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : MaterialActionButton(context, role(context, attrs, defStyleAttr), {}) {
    private var explicitDescription: CharSequence? = null
    private var showFocusOutline = false
    private val outlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    var text: CharSequence
        get() = label
        set(value) {
            bind(value.toString(), isEnabled, context.nativeThemeIsDark())
            explicitDescription?.let { contentDescription = it }
        }

    init {
        val style = R.styleable.core_ui_common_NativeXmlButton
        val values = context.obtainStyledAttributes(attrs, style, defStyleAttr, 0)
        try {
            id = values.getResourceId(R.styleable.core_ui_common_NativeXmlButton_android_id, View.NO_ID)
            visibility = when (values.getInt(R.styleable.core_ui_common_NativeXmlButton_android_visibility, 0)) {
                1 -> INVISIBLE
                2 -> GONE
                else -> VISIBLE
            }
            explicitDescription = values.getText(R.styleable.core_ui_common_NativeXmlButton_android_contentDescription)
            showFocusOutline = values.getBoolean(R.styleable.core_ui_common_NativeXmlButton_core_ui_common_showKeyboardFocusOutline, false)
            isEnabled = values.getBoolean(R.styleable.core_ui_common_NativeXmlButton_android_enabled, true)
            text = values.getText(R.styleable.core_ui_common_NativeXmlButton_android_text) ?: ""
            val icon = values.getDrawable(R.styleable.core_ui_common_NativeXmlButton_android_drawableStart)
                ?: values.getDrawable(R.styleable.core_ui_common_NativeXmlButton_android_drawableLeft)
            if (icon != null) setLeadingIcon(icon)
        } finally {
            values.recycle()
        }
        rebindAppearance()
    }

    fun setText(@StringRes resource: Int) { text = context.getText(resource) }

    fun rebindAppearance() {
        val dark = context.nativeThemeIsDark()
        bind(label, isEnabled, dark)
        explicitDescription?.let { contentDescription = it }
        if (showFocusOutline) {
            outlinePaint.color = context.nativeSemanticPalette(dark).onSurface
            outlinePaint.strokeWidth = 2f * resources.displayMetrics.density
            invalidate()
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (showFocusOutline && isEnabled && isFocused) {
            val inset = outlinePaint.strokeWidth / 2
            val radius = height / 2f - inset
            canvas.drawRoundRect(inset, inset, width - inset, height - inset, radius, radius, outlinePaint)
        }
    }

    override fun performClick(): Boolean = hasOnClickListeners() && super.performClick()

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        if (action == AccessibilityNodeInfo.ACTION_CLICK) return performClick()
        return super.performAccessibilityAction(action, arguments)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        rebindAppearance()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != VISIBLE) cancelInput()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (!isVisible) cancelInput()
    }

    private companion object {
        fun role(context: Context, attrs: AttributeSet?, defStyleAttr: Int): Role {
            val values = context.obtainStyledAttributes(attrs, intArrayOf(R.attr.core_ui_common_useTextAction), defStyleAttr, 0)
            return try { if (values.getBoolean(0, false)) Role.TEXT else Role.TONAL } finally { values.recycle() }
        }
    }
}
