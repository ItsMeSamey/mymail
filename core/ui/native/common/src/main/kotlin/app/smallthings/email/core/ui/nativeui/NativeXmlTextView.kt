package app.smallthings.email.core.ui.nativeui

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Typeface
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import android.widget.TextView
import app.smallthings.email.compat.core.ui.nativeui.common.R
import app.smallthings.email.core.ui.theme.api.ReverbUiEnvironment
import smallthingz.ui.components.NativeUiAppearance
import smallthingz.ui.components.NativeText
import smallthingz.ui.components.NativeTextRole
import smallthingz.ui.components.NativeTextStyle
import smallthingz.ui.controls.ControlPalette
import smallthingz.ui.unit.Density

/**
 * XML construction for the library's retained TextView-based text component.
 *
 * Android parses the existing text/view attributes once. Layout parameters remain the
 * inflater/parent's responsibility. Rich CharSequences, selection, links and baseline
 * measurement continue to use TextView; this does not flatten text to a String.
 */
open class NativeXmlTextView private constructor(
    context: Context,
    private val xml: XmlText,
    initialColors: NativeXmlTextColors,
) : NativeText(
    context, initialColors.windowScheme.pageControls, xml.nativeStyle, NativeTextRole.CONTENT, initializeOwnInk = false,
) {
    @JvmOverloads
    constructor(context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = android.R.attr.textViewStyle) :
        this(context, XmlText(context, attrs, defStyleAttr), NativeXmlTextColors.forInflation(context))

    private var ready = false
    private var nativeRefresh = false
    private var retainedSizeUnit = TypedValue.COMPLEX_UNIT_SP
    private var retainedSize = xml.nativeStyle.sizeSp
    private var retainedTypeface: Typeface? = xml.source.typeface
    private var retainedLetterSpacing = xml.source.letterSpacing
    private var retainedFontPadding = xml.source.includeFontPadding
    private var retainedSpacingExtra = xml.source.lineSpacingExtra
    private var retainedSpacingMultiplier = xml.source.lineSpacingMultiplier
    private var retainedLineHeight: Int? = xml.lineHeight(context)
    private var lineHeightOverridden = false
    private var explicitColors: ColorStateList? = null
    private var boundNativeRole: NativeTextRole? = null
    private var explicitHintColors: ColorStateList? = null
    private var hasExplicitHintColors = false
    private var explicitLinkColors: ColorStateList? = null
    private var hasExplicitLinkColors = false
    private var explicitHighlightColor: Int? = null
    private var channelSnapshotReady = false
    private var appliedHintColors: ColorStateList? = null
    private var appliedLinkColors: ColorStateList? = null

    init {
        val source = xml.source
        id = source.id
        visibility = source.visibility
        isEnabled = source.isEnabled
        isDuplicateParentStateEnabled = source.isDuplicateParentStateEnabled
        importantForAccessibility = source.importantForAccessibility
        accessibilityLiveRegion = source.accessibilityLiveRegion
        contentDescription = source.contentDescription
        labelFor = source.labelFor
        tooltipText = source.tooltipText
        layoutDirection = xml.layoutDirection
        textDirection = xml.textDirection
        textAlignment = xml.textAlignment
        background = source.background
        backgroundTintList = source.backgroundTintList
        backgroundTintMode = source.backgroundTintMode
        foreground = source.foreground
        minimumWidth = source.minimumWidth
        minimumHeight = source.minimumHeight
        if (source.maxWidth >= 0) maxWidth = source.maxWidth
        if (source.maxHeight >= 0) maxHeight = source.maxHeight
        if (source.minWidth >= 0) minWidth = source.minWidth
        if (source.minHeight >= 0) minHeight = source.minHeight
        if (source.isPaddingRelative) {
            setPaddingRelative(source.paddingStart, source.paddingTop, source.paddingEnd, source.paddingBottom)
        } else {
            setPadding(source.paddingLeft, source.paddingTop, source.paddingRight, source.paddingBottom)
        }
        gravity = source.gravity
        setSingleLine(xml.singleLine)
        if (source.maxLines >= 0) maxLines = source.maxLines
        if (source.minLines >= 0) minLines = source.minLines
        ellipsize = source.ellipsize
        includeFontPadding = source.includeFontPadding
        textScaleX = source.textScaleX
        letterSpacing = source.letterSpacing
        setTypeface(source.typeface)
        setTextColor(source.textColors)
        setHintTextColor(source.hintTextColors)
        setLinkTextColor(source.linkTextColors)
        highlightColor = source.highlightColor
        hint = source.hint
        autoLinkMask = source.autoLinkMask
        linksClickable = source.linksClickable
        setTextIsSelectable(source.isTextSelectable)
        movementMethod = source.movementMethod
        transformationMethod = source.transformationMethod
        setCompoundDrawablesRelative(
            source.compoundDrawablesRelative[0], source.compoundDrawablesRelative[1],
            source.compoundDrawablesRelative[2], source.compoundDrawablesRelative[3],
        )
        compoundDrawablePadding = source.compoundDrawablePadding
        compoundDrawableTintList = source.compoundDrawableTintList
        compoundDrawableTintMode = source.compoundDrawableTintMode
        breakStrategy = source.breakStrategy
        hyphenationFrequency = source.hyphenationFrequency
        justificationMode = source.justificationMode
        setFontFeatureSettings(source.fontFeatureSettings)
        setLineSpacing(source.lineSpacingExtra, source.lineSpacingMultiplier)
        setText(source.text, xml.bufferType)
        setFocusable(source.focusable)
        isFocusableInTouchMode = source.isFocusableInTouchMode
        isClickable = source.isClickable
        isLongClickable = source.isLongClickable
        isHorizontalScrollBarEnabled = source.isHorizontalScrollBarEnabled
        isVerticalScrollBarEnabled = source.isVerticalScrollBarEnabled
        if (isHorizontalScrollBarEnabled || isVerticalScrollBarEnabled) {
            isScrollbarFadingEnabled = true
            if (!source.isScrollbarFadingEnabled) {
                // This View is constructed without XML. Let Android create its scrollbar drawable
                // before switching to the always-visible state used by foreground drawing.
                awakenScrollBars()
                isScrollbarFadingEnabled = false
            }
        }
        ready = true
        xml.releaseSource()
        bindNativePalette(initialColors.windowScheme.pageControls, initialColors)
    }

    /** Palette binding for XML nodes also retains explicit XML/programmatic text colors. */
    fun bindNativePalette(palette: ControlPalette) {
        bindNativePalette(palette, NativeXmlTextColors(context))
    }

    private fun bindWindowPalette() {
        val colors = NativeXmlTextColors(context)
        bindNativePalette(colors.windowScheme.pageControls, colors)
    }

    private fun bindNativePalette(palette: ControlPalette, sources: NativeXmlTextColors) {
        captureExternalChannelColors()
        refreshing { applyPalette(palette) }
        val colors = explicitColors ?: boundNativeRole?.let {
            sources.role(palette, it)
        } ?: xml.inkColors.resolve(sources)
        super.setTextColor(colors)
        super.setHintTextColor(if (hasExplicitHintColors) explicitHintColors else xml.hintColors.resolve(sources))
        super.setLinkTextColor(if (hasExplicitLinkColors) explicitLinkColors else xml.linkColors.resolve(sources))
        super.setHighlightColor(explicitHighlightColor ?: xml.highlightColors.resolve(sources).defaultColor)
        appliedHintColors = hintTextColors
        appliedLinkColors = linkTextColors
        channelSnapshotReady = true
    }

    /** Retains the owner's semantic role across palette/configuration changes. */
    fun bindNativeTextRole(role: NativeTextRole) {
        bindNativeTextRole(role, NativeXmlTextColors(context))
    }

    private fun bindNativeTextRole(role: NativeTextRole, colors: NativeXmlTextColors) {
        explicitColors = null
        boundNativeRole = role
        refreshing { setRole(role) }
        bindNativePalette(colors.windowScheme.pageControls, colors)
    }

    companion object {
        /** Pass the window freshly resolved from owner.context for this bind. Child theme overlays resolve independently. */
        fun bindNativeTextRoles(owner: View, window: ReverbUiEnvironment, roles: Map<Int, NativeTextRole>) {
            val context = owner.context
            val sources = NativeXmlTextColors(context) { dark ->
                if (dark == window.darkTheme) window.colors else NativeUiAppearance.Default.resolveColorScheme(context, dark)
            }
            for ((id, role) in roles) {
                val label = owner.findViewById<NativeXmlTextView>(id)
                if (label.context === context) label.bindNativeTextRole(role, sources) else label.bindNativeTextRole(role)
            }
        }
    }

    override fun setTextSize(unit: Int, size: Float) {
        if (ready && nativeRefresh) {
            super.setTextSize(retainedSizeUnit, retainedSize)
        } else {
            super.setTextSize(unit, size)
            if (ready) {
                retainedSizeUnit = unit
                retainedSize = size
            }
        }
    }

    override fun setTypeface(tf: Typeface?) {
        if (ready && nativeRefresh) {
            super.setTypeface(retainedTypeface)
        } else {
            super.setTypeface(tf)
            if (ready) retainedTypeface = typeface
        }
    }

    override fun setTypeface(tf: Typeface?, style: Int) {
        if (!ready || nativeRefresh) {
            super.setTypeface(tf, style)
        } else {
            // TextView resolves a null/default family and synthetic bold/italic itself.
            super.setTypeface(tf, style)
            retainedTypeface = typeface
        }
    }

    override fun setIncludeFontPadding(includePad: Boolean) {
        if (ready && nativeRefresh) {
            super.setIncludeFontPadding(retainedFontPadding)
        } else {
            super.setIncludeFontPadding(includePad)
            if (ready) retainedFontPadding = includePad
        }
    }

    override fun setLetterSpacing(letterSpacing: Float) {
        if (ready && nativeRefresh) {
            super.setLetterSpacing(retainedLetterSpacing)
        } else {
            super.setLetterSpacing(letterSpacing)
            if (ready) retainedLetterSpacing = letterSpacing
        }
    }

    override fun setLineSpacing(add: Float, mult: Float) {
        if (ready && nativeRefresh) {
            val fixed = retainedLineHeight
            if (fixed == null) {
                super.setLineSpacing(retainedSpacingExtra, retainedSpacingMultiplier)
            } else {
                super.setLineSpacing((fixed - paint.getFontMetricsInt(null)).toFloat(), 1f)
            }
        } else {
            super.setLineSpacing(add, mult)
            if (ready) {
                retainedLineHeight = null
                lineHeightOverridden = true
                retainedSpacingExtra = add
                retainedSpacingMultiplier = mult
            }
        }
    }

    override fun setLineHeight(lineHeight: Int) {
        if (ready && !nativeRefresh) {
            retainedLineHeight = lineHeight
            lineHeightOverridden = true
        }
        super.setLineHeight(lineHeight)
        if (ready) retainedLineHeight = lineHeight
    }

    override fun setTextColor(color: Int) {
        super.setTextColor(color)
        if (ready && !nativeRefresh) {
            explicitColors = ColorStateList.valueOf(color)
            boundNativeRole = null
        }
    }

    override fun setTextColor(colors: ColorStateList?) {
        super.setTextColor(colors)
        if (ready && !nativeRefresh) {
            explicitColors = colors
            boundNativeRole = null
        }
    }

    /** Explicit ownership, including reasserting an identical list or cached scalar color. */
    fun setExplicitHintTextColor(colors: ColorStateList?) {
        super.setHintTextColor(colors)
        explicitHintColors = colors
        hasExplicitHintColors = true
        appliedHintColors = hintTextColors
    }

    fun setExplicitHintTextColor(color: Int) = setExplicitHintTextColor(ColorStateList.valueOf(color))

    fun setExplicitLinkTextColor(colors: ColorStateList?) {
        super.setLinkTextColor(colors)
        explicitLinkColors = colors
        hasExplicitLinkColors = true
        appliedLinkColors = linkTextColors
    }

    fun setExplicitLinkTextColor(color: Int) = setExplicitLinkTextColor(ColorStateList.valueOf(color))

    private fun captureExternalChannelColors() {
        if (!ready || nativeRefresh || !channelSnapshotReady) return
        // Platform hint/link setters are final. Changed list references (including null)
        // are observable; identical-object writes require the explicit APIs above.
        val hints = hintTextColors
        if (hints !== appliedHintColors) {
            explicitHintColors = hints
            hasExplicitHintColors = true
        }
        val links = linkTextColors
        if (links !== appliedLinkColors) {
            explicitLinkColors = links
            hasExplicitLinkColors = true
        }
    }

    private fun captureAppearanceChannelColors(appearanceContext: Context, resource: Int) {
        val attributes = R.styleable.core_ui_common_NativeXmlTextColors
        val raw = appearanceContext.resources.newTheme().obtainStyledAttributes(resource, attributes)
        val resolved = appearanceContext.obtainStyledAttributes(resource, attributes)
        try {
            // Match TextView: supplied non-null appearance values are applied. A typography-only
            // appearance must not freeze channels that are still owned by the native palette.
            if (
                raw.hasValue(R.styleable.core_ui_common_NativeXmlTextColors_android_textColorHint) &&
                resolved.getColorStateList(R.styleable.core_ui_common_NativeXmlTextColors_android_textColorHint) != null
            ) {
                explicitHintColors = hintTextColors
                hasExplicitHintColors = true
            }
            if (
                raw.hasValue(R.styleable.core_ui_common_NativeXmlTextColors_android_textColorLink) &&
                resolved.getColorStateList(R.styleable.core_ui_common_NativeXmlTextColors_android_textColorLink) != null
            ) {
                explicitLinkColors = linkTextColors
                hasExplicitLinkColors = true
            }
        } finally {
            resolved.recycle()
            raw.recycle()
        }
    }

    override fun setHighlightColor(color: Int) {
        super.setHighlightColor(color)
        if (ready && !nativeRefresh) explicitHighlightColor = color
    }

    override fun setTextAppearance(context: Context, resId: Int) {
        super.setTextAppearance(context, resId)
        if (ready && !nativeRefresh) {
            retainCurrentTypography()
            captureAppearanceChannelColors(context, resId)
        }
    }

    override fun setTextAppearance(resId: Int) {
        super.setTextAppearance(resId)
        if (ready && !nativeRefresh) {
            retainCurrentTypography()
            captureAppearanceChannelColors(context, resId)
        }
    }

    private fun retainCurrentTypography() {
        retainedSizeUnit = TypedValue.COMPLEX_UNIT_SP
        retainedSize = with(Density(context)) { textSize.toSp().value }
        retainedTypeface = typeface
        retainedLetterSpacing = letterSpacing
        retainedFontPadding = includeFontPadding
        retainedLineHeight = null
        retainedSpacingExtra = lineSpacingExtra
        retainedSpacingMultiplier = lineSpacingMultiplier
        explicitColors = textColors
        boundNativeRole = null
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // NativeText refreshes typography before TextView measurement. Redirect those
        // setters to the retained caller values, rather than restoring after layout.
        refreshing { super.onMeasure(widthMeasureSpec, heightMeasureSpec) }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        captureExternalChannelColors()
        if (!lineHeightOverridden) retainedLineHeight = xml.lineHeight(context)
        refreshing {
            super.onConfigurationChanged(newConfig)
            bindWindowPalette()
        }
    }

    private inline fun refreshing(block: () -> Unit) {
        val previous = nativeRefresh
        nativeRefresh = true
        try { block() } finally { nativeRefresh = previous }
    }
}

private class XmlText(context: Context, attrs: AttributeSet?, private val defStyleAttr: Int) {
    private var parsed: TextView? = TextView(context, attrs, defStyleAttr)
    val source: TextView get() = checkNotNull(parsed)
    private val appearance: Int
    val inkColors = NativeXmlColorSource(context, attrs, defStyleAttr, android.R.attr.textColor)
    val hintColors = NativeXmlColorSource(context, attrs, defStyleAttr, android.R.attr.textColorHint)
    val linkColors = NativeXmlColorSource(context, attrs, defStyleAttr, android.R.attr.textColorLink)
    val highlightColors = NativeXmlColorSource(context, attrs, defStyleAttr, android.R.attr.textColorHighlight)
    val layoutDirection: Int
    val textDirection: Int
    val textAlignment: Int
    val singleLine: Boolean
    val bufferType: TextView.BufferType
    val nativeStyle: NativeTextStyle
    private val lineHeightValue: TypedValue?

    init {
        val values = context.obtainStyledAttributes(
            attrs,
            R.styleable.core_ui_common_NativeXmlTextView,
            defStyleAttr, 0,
        )
        var resolvedLineHeight: TypedValue? = null
        try {
            appearance = values.getResourceId(R.styleable.core_ui_common_NativeXmlTextView_android_textAppearance, 0)
            layoutDirection = values.getInt(R.styleable.core_ui_common_NativeXmlTextView_android_layoutDirection, android.view.View.LAYOUT_DIRECTION_INHERIT)
            textDirection = values.getInt(R.styleable.core_ui_common_NativeXmlTextView_android_textDirection, android.view.View.TEXT_DIRECTION_INHERIT)
            textAlignment = values.getInt(R.styleable.core_ui_common_NativeXmlTextView_android_textAlignment, android.view.View.TEXT_ALIGNMENT_INHERIT)
            resolvedLineHeight = values.peekValue(R.styleable.core_ui_common_NativeXmlTextView_android_lineHeight)?.let { TypedValue().apply { setTo(it) } }
            singleLine = values.getBoolean(R.styleable.core_ui_common_NativeXmlTextView_android_singleLine, false)
            bufferType = when (values.getInt(R.styleable.core_ui_common_NativeXmlTextView_android_bufferType, 0)) {
                1 -> TextView.BufferType.SPANNABLE
                2 -> TextView.BufferType.EDITABLE
                else -> TextView.BufferType.NORMAL
            }

        } finally {
            values.recycle()
        }
        if (resolvedLineHeight == null && appearance != 0) {
            val typography = context.obtainStyledAttributes(appearance, intArrayOf(android.R.attr.lineHeight))
            try { resolvedLineHeight = typography.peekValue(0)?.let { TypedValue().apply { setTo(it) } } }
            finally { typography.recycle() }
        }
        lineHeightValue = resolvedLineHeight
        lineHeight(context)?.let { source.setLineHeight(it) }
        // The two remaining app:fontFamily XML uses are literal platform families.
        attrs?.getAttributeValue("http://schemas.android.com/apk/res-auto", "fontFamily")
            ?.takeIf { !it.startsWith("@") && !it.startsWith("?") }
            ?.let { source.typeface = Typeface.create(it, source.typeface?.style ?: Typeface.NORMAL) }
        // All active XML text families are platform families; retain the actual resolved
        // Typeface separately so native metric refresh cannot replace weighted/mono text.
        nativeStyle = NativeTextStyle(
            sizeSp = with(Density(context)) { source.textSize.toSp().value },
            lineHeightSp = null,
            weight = source.typeface?.weight ?: 400,
            italic = source.typeface?.isItalic == true,
            letterSpacing = source.letterSpacing,
            includeFontPadding = source.includeFontPadding,
        )
    }

    fun releaseSource() { parsed = null }

    fun lineHeight(context: Context): Int? = lineHeightValue?.let { value ->
        if (value.resourceId != 0) context.resources.getDimensionPixelSize(value.resourceId)
        else if (value.type == TypedValue.TYPE_DIMENSION)
            TypedValue.complexToDimensionPixelSize(value.data, context.resources.displayMetrics)
        else null
    }

}
