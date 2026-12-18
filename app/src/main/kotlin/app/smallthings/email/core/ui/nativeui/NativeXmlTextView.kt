package app.smallthings.email.core.ui.nativeui

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Typeface
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import org.smallthingz.ui.NativeRichTextView
import app.smallthings.email.android.R
import org.smallthingz.ui.NativeTextInk

/**
 * XML construction for the library's retained TextView-based text component.
 *
 * Android parses the existing text/view attributes once. Layout parameters remain the
 * inflater/parent's responsibility. Rich CharSequences, selection, links and baseline
 * measurement continue to use TextView; this does not flatten text to a String.
 */
open class NativeXmlTextView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.textViewStyle,
) : NativeRichTextView(context, attrs, defStyleAttr) {
    private val xml = XmlText(context, attrs, defStyleAttr)
    private var ready = false
    private var nativeRefresh = false
    private var lineHeightOverridden = false
    private var explicitColors: ColorStateList? = null
    private var boundNativeRole: NativeTextInk? = null
    private var explicitHintColors: ColorStateList? = null
    private var hasExplicitHintColors = false
    private var explicitLinkColors: ColorStateList? = null
    private var hasExplicitLinkColors = false
    private var explicitHighlightColor: Int? = null
    private var channelSnapshotReady = false
    private var appliedHintColors: ColorStateList? = null
    private var appliedLinkColors: ColorStateList? = null

    init {
        retainTextDimension(xml.size)
        xml.lineHeight(context)?.let(::setLineHeight)
        attrs?.getAttributeValue("http://schemas.android.com/apk/res-auto", "fontFamily")
            ?.takeUnless { it.startsWith("@") || it.startsWith("?") }
            ?.let { typeface = Typeface.create(it, typeface?.style ?: Typeface.NORMAL) }
        ready = true
        val initialColors = NativeXmlTextColors.forInflation(context)
        bindNativePalette(initialColors.pageInk, initialColors)
    }

    /** Palette binding for XML nodes also retains explicit XML/programmatic text colors. */
    fun bindNativePalette(palette: XmlTextPalette) {
        bindNativePalette(palette, NativeXmlTextColors(context))
    }

    private fun bindWindowPalette() {
        val colors = NativeXmlTextColors(context)
        bindNativePalette(colors.pageInk, colors)
    }

    private fun bindNativePalette(palette: XmlTextPalette, sources: NativeXmlTextColors) {
        captureExternalChannelColors()
        val colors = explicitColors ?: boundNativeRole?.let {
            sources.role(palette, it)
        } ?: xml.colors.ink.resolve(sources)
        super.setTextColor(colors)
        super.setHintTextColor(if (hasExplicitHintColors) explicitHintColors else xml.colors.hint.resolve(sources))
        super.setLinkTextColor(if (hasExplicitLinkColors) explicitLinkColors else xml.colors.link.resolve(sources))
        super.setHighlightColor(explicitHighlightColor ?: xml.colors.highlight.resolve(sources).defaultColor)
        appliedHintColors = hintTextColors
        appliedLinkColors = linkTextColors
        channelSnapshotReady = true
    }

    /** Retains the owner's semantic role across palette/configuration changes. */
    fun bindNativeTextRole(role: NativeTextInk) {
        bindNativeTextRole(role, NativeXmlTextColors(context))
    }

    private fun bindNativeTextRole(role: NativeTextInk, colors: NativeXmlTextColors) {
        explicitColors = null
        boundNativeRole = role
        bindNativePalette(colors.pageInk, colors)
    }

    companion object {
        /** Share one palette resolution for siblings. Themed child overlays resolve independently. */
        fun bindNativeTextRoles(owner: View, roles: Map<Int, NativeTextInk>) {
            val context = owner.context
            val sources = NativeXmlTextColors(context)
            for ((id, role) in roles) {
                val label = owner.findViewById<NativeXmlTextView>(id)
                if (label.context === context) label.bindNativeTextRole(role, sources) else label.bindNativeTextRole(role)
            }
        }
    }

    override fun setLineSpacing(add: Float, mult: Float) {
        super.setLineSpacing(add, mult)
        if (ready && !nativeRefresh) lineHeightOverridden = true
    }

    override fun setLineHeight(lineHeight: Int) {
        super.setLineHeight(lineHeight)
        if (ready && !nativeRefresh) lineHeightOverridden = true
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
            retainAppearance(context, resId)
            captureAppearanceChannelColors(context, resId)
        }
    }

    override fun setTextAppearance(resId: Int) {
        super.setTextAppearance(resId)
        if (ready && !nativeRefresh) {
            retainAppearance(context, resId)
            captureAppearanceChannelColors(context, resId)
        }
    }

    private fun retainAppearance(context: Context, resource: Int) {
        val values = context.obtainStyledAttributes(resource, intArrayOf(android.R.attr.textSize))
        try {
            values.peekValue(0)?.let(::retainTextDimension)
        } finally {
            values.recycle()
        }
        explicitColors = textColors
        boundNativeRole = null
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        captureExternalChannelColors()
        refreshing {
            super.onConfigurationChanged(newConfig)
            if (!lineHeightOverridden) xml.lineHeight(context)?.let(::setLineHeight)
            bindWindowPalette()
        }
    }

    private inline fun refreshing(block: () -> Unit) {
        val previous = nativeRefresh
        nativeRefresh = true
        try { block() } finally { nativeRefresh = previous }
    }
}

private class XmlText(context: Context, attrs: AttributeSet?, defStyleAttr: Int) {
    val colors = NativeXmlColorSources(context, attrs, defStyleAttr)
    val size: TypedValue?
    private val height: TypedValue?

    init {
        val properties = intArrayOf(android.R.attr.textAppearance, android.R.attr.textSize, android.R.attr.lineHeight)
        val values = context.obtainStyledAttributes(attrs, properties, defStyleAttr, 0)
        try {
            val appearance = values.getResourceId(0, 0)
            val inherited = if (appearance == 0) null else context.obtainStyledAttributes(appearance, properties)
            try {
                fun dimension(index: Int) = (values.peekValue(index) ?: inherited?.peekValue(index))?.let {
                    TypedValue().apply { setTo(it) }
                }
                size = dimension(1)
                height = dimension(2)
            } finally {
                inherited?.recycle()
            }
        } finally {
            values.recycle()
        }
    }

    fun lineHeight(context: Context): Int? = height?.let {
        if (it.resourceId != 0) context.resources.getDimensionPixelSize(it.resourceId)
        else if (it.type == TypedValue.TYPE_DIMENSION)
            TypedValue.complexToDimensionPixelSize(it.data, context.resources.displayMetrics)
        else null
    }
}
