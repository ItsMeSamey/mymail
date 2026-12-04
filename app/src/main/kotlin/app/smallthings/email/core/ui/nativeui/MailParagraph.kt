package app.smallthings.email.core.ui.nativeui

import android.content.Context
import android.content.res.Configuration
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import android.text.Layout
import android.text.SpannableString
import android.text.Spanned
import android.text.style.LineHeightSpan
import android.widget.TextView.BufferType
import android.util.TypedValue
import androidx.emoji2.text.EmojiCompat
import app.smallthings.email.android.R
import org.smallthingz.ui.NativeRichTextView
import org.smallthingz.ui.NativeSemanticPalette
import org.smallthingz.ui.NativeSurfaceMaterial
import kotlin.math.ceil

/** Mail's authored paragraph styles, using the shared native-ui SP curves on every API level. */
internal enum class MailParagraphRole(val appearance: Int) {
    BODY_SMALL(R.style.TextAppearance_Email_BodySmall),
    BODY_MEDIUM(R.style.TextAppearance_Email_BodyMedium),
    BODY_LARGE(R.style.TextAppearance_Email_BodyLarge),
}

internal fun Context.mailParagraphColors(): NativeSemanticPalette =
    NativeSemanticPalette.resolve(this, NativeSurfaceMaterial.isDark(this, androidx.appcompat.R.attr.isLightTheme))

internal class MailParagraph(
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
        private val height: Int,
        private val primaryAscent: Int,
        private val primaryDescent: Int,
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
            // A fallback font can grow a run without changing the authored baseline distance.
            fm.ascent = firstAscent
            val finalLine = end == value.length && (start == end || value.lastOrNull() != '\n')
            val trailingBreak = end == value.length && start < end && value[end - 1] == '\n'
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
        val attrs = context.obtainStyledAttributes(role.appearance,
            intArrayOf(android.R.attr.textSize, android.R.attr.lineHeight))
        val sizeSp: Float
        val heightSp: Float
        try {
            sizeSp = TypedValue.complexToFloat(attrs.peekValue(0).data)
            heightSp = TypedValue.complexToFloat(attrs.peekValue(1).data)
        } finally {
            attrs.recycle()
        }
        val adjustment = if (Build.VERSION.SDK_INT >= 31) resources.configuration.fontWeightAdjustment
            .takeUnless { it == Configuration.FONT_WEIGHT_ADJUSTMENT_UNDEFINED } ?: 0 else 0
        typeface = Typeface.create(Typeface.DEFAULT, (400 + adjustment).coerceIn(1, 1000), false)
        val metrics = NativeSurfaceMaterial.textMetrics(context, sizeSp, heightSp)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, metrics.sizePx)
        letterSpacing = 0f
        val font = paint.fontMetricsInt
        paragraphLeading = ParagraphLeading(ceil(metrics.lineHeightPxF).toInt(),
            font.ascent, font.descent)
        if (!text.isNullOrEmpty()) setTextKeepState(text)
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
