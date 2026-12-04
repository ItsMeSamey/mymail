package app.smallthings.email.core.ui.nativeui

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.TypedArray
import android.content.res.XmlResourceParser
import android.graphics.Color
import android.util.SparseArray
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.annotation.LayoutRes
import androidx.annotation.StyleableRes
import app.smallthings.email.android.R
import app.smallthings.email.android.R as ThemeColorsR
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import app.smallthings.email.core.ui.theme.api.nativeSemanticThemeColor
import kotlin.math.roundToInt
import org.xmlpull.v1.XmlPullParser
import org.smallthingz.ui.NativeSemanticPalette
import org.smallthingz.ui.NativeTextInk

private const val ANDROID = "http://schemas.android.com/apk/res/android"

/** Foregrounds for an app-owned XML label, including a caller's explicit palette override. */
data class XmlTextPalette(
    val content: Int,
    val muted: Int,
    val accent: Int,
    val onAccent: Int,
    val selection: Int,
    val disabled: Int,
) {
    internal constructor(colors: NativeSemanticPalette) : this(
        colors.onSurface, colors.onSurfaceVariant, colors.primary, colors.onPrimary,
        colors.pageSelection, colors.pageDisabledContent,
    )
}

/**
 * Shares native XML text colors only while this inflater builds one hierarchy. Text in a
 * different themed context resolves independently, and subsequent binds see the live palette.
 */
fun LayoutInflater.inflateWithNativeTextColors(@LayoutRes resource: Int, parent: ViewGroup?, attachToRoot: Boolean): View =
    NativeXmlTextColors.duringInflation(context) { inflate(resource, parent, attachToRoot) }

/** Keeps color provenance until binding; resource IDs, never resolved RGB, identify owned selectors. */
internal class NativeXmlTextColors(
    val context: Context,
    resolveScheme: (Boolean) -> NativeSemanticPalette = { NativeSemanticPalette.resolve(context, it) },
) {
    // One instance per inflation or bind. A later bind observes even in-place window theme changes.
    private val darkWindow = context.nativeThemeIsDark()
    private val light by lazy(LazyThreadSafetyMode.NONE) { resolveScheme(false) }
    private val dark by lazy(LazyThreadSafetyMode.NONE) { resolveScheme(true) }
    private var projectedSelectors: SparseArray<ColorStateList>? = null
    val windowScheme: NativeSemanticPalette get() = if (darkWindow) dark else light

    val pageInk by lazy(LazyThreadSafetyMode.NONE) { XmlTextPalette(windowScheme) }

    companion object {
        private val inflationColors = ThreadLocal<NativeXmlTextColors>()

        fun forInflation(context: Context): NativeXmlTextColors =
            inflationColors.get()?.takeIf { it.context === context } ?: NativeXmlTextColors(context)

        fun <T> duringInflation(context: Context, inflate: () -> T): T {
            val previous = inflationColors.get()
            if (previous?.context === context) return inflate()
            inflationColors.set(NativeXmlTextColors(context))
            try {
                return inflate()
            } finally {
                if (previous == null) inflationColors.remove() else inflationColors.set(previous)
            }
        }
    }

    fun role(palette: XmlTextPalette, role: NativeTextInk): ColorStateList {
        val ink = when (role) {
            NativeTextInk.CONTENT -> palette.content
            NativeTextInk.MUTED -> palette.muted
            NativeTextInk.ACCENT -> palette.accent
            NativeTextInk.ON_ACCENT -> palette.onAccent
        }
        return ColorStateList(
            arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf(android.R.attr.state_selected), intArrayOf()),
            intArrayOf(palette.disabled, ink, ink),
        )
    }

    fun attribute(attribute: Int, depth: Int = 0): ColorStateList? {
        if (depth >= 16) return null
        nativeSemanticThemeColor(attribute) { windowScheme }?.let { return ColorStateList.valueOf(it) }
        val value = TypedValue()
        if (!context.theme.resolveAttribute(attribute, value, false)) return null
        if (value.type == TypedValue.TYPE_ATTRIBUTE && value.data == attribute) return null
        return fromValue(value, depth + 1)
    }

    fun style(style: Int, attribute: Int = android.R.attr.textColor): ColorStateList? {
        // An empty theme preserves unresolved semantic attributes and inherited style precedence.
        val values = context.resources.newTheme().obtainStyledAttributes(style, intArrayOf(attribute))
        return try {
            values.peekValue(0)?.let { fromValue(it) }
        } finally {
            values.recycle()
        }
    }

    private fun fromValue(value: TypedValue, depth: Int = 0): ColorStateList? = when {
        value.type == TypedValue.TYPE_ATTRIBUTE -> attribute(value.data, depth + 1)
        value.resourceId != 0 -> resource(value.resourceId)
        value.type == TypedValue.TYPE_REFERENCE && value.data != 0 -> resource(value.data)
        value.type in TypedValue.TYPE_FIRST_COLOR_INT..TypedValue.TYPE_LAST_COLOR_INT -> ColorStateList.valueOf(value.data)
        else -> null
    }

    fun resource(resource: Int): ColorStateList {
        val selector = when (resource) {
            ThemeColorsR.color.email_default_color_primary_text -> OwnedTextSelector.PRIMARY_LIGHT
            ThemeColorsR.color.email_dark_default_color_primary_text -> OwnedTextSelector.PRIMARY_DARK
            ThemeColorsR.color.email_default_color_secondary_text -> OwnedTextSelector.SECONDARY_LIGHT
            ThemeColorsR.color.email_dark_default_color_secondary_text -> OwnedTextSelector.SECONDARY_DARK
            ThemeColorsR.color.email_primary_text_disable_only -> OwnedTextSelector.DISABLE_ONLY_LIGHT
            ThemeColorsR.color.email_dark_primary_text_disable_only -> OwnedTextSelector.DISABLE_ONLY_DARK
            ThemeColorsR.color.email_hint_foreground -> OwnedTextSelector.HINT_LIGHT
            ThemeColorsR.color.email_dark_hint_foreground -> OwnedTextSelector.HINT_DARK
            ThemeColorsR.color.email_highlighted_text -> OwnedTextSelector.HIGHLIGHT_LIGHT
            ThemeColorsR.color.email_dark_highlighted_text -> OwnedTextSelector.HIGHLIGHT_DARK
            ThemeColorsR.color.email_native_text_link -> OwnedTextSelector.LINK
            ThemeColorsR.color.email_native_text_link_inverse -> OwnedTextSelector.LINK_INVERSE
            ThemeColorsR.color.email_native_text_highlight_primary_fixed_dim -> OwnedTextSelector.PRIMARY_FIXED_HIGHLIGHT
            else -> null
        }
        if (selector != null) {
            projectedSelectors?.get(resource)?.let { return it }
            val projected = context.resources.getXml(resource).use { projectOwnedSelector(selector, it) }
            if (projected != null) {
                val cache = projectedSelectors ?: SparseArray<ColorStateList>().also { projectedSelectors = it }
                cache.put(resource, projected)
                return projected
            }
        }
        return context.getColorStateList(resource)
    }

    /**
     * Project only these app-owned selector contracts. Their item ordering, state specs and
     * alpha remain in XML; an unexpected new form stays with Android's original inflater.
     */
    internal fun projectOwnedSelector(selector: OwnedTextSelector, parser: XmlPullParser): ColorStateList? {
        // These existing resources name an explicit light/dark variant. Themes swap
        // them for inverse text; do not accidentally project both to the window's ink.
        val scheme = if (selector.darkTheme ?: darkWindow) dark else light
        val compiledParser = parser as? XmlResourceParser
        val states = mutableListOf<IntArray>()
        val colors = mutableListOf<Int>()
        var rootDepth = -1
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType != XmlPullParser.START_TAG) continue
            if (rootDepth == -1) {
                if (parser.name != "selector") return null
                rootDepth = parser.depth
                continue
            }
            if (parser.name != "item" || parser.depth != rootDepth + 1) return null
            if (parser.getAttributeValue(ANDROID, "color") == null) return null
            val state = mutableListOf<Int>()
            var alpha = 1f
            for (index in 0 until parser.attributeCount) {
                if (parser.getAttributeNamespace(index) != ANDROID) return null
                val attribute = parser.getAttributeName(index)
                val raw = parser.getAttributeValue(index)
                when {
                    attribute == "color" -> Unit // The selector's named contract determines its native role.
                    attribute == "alpha" -> alpha = raw.toFloatOrNull()?.takeIf { it in 0f..1f } ?: return null
                    attribute.startsWith("state_") -> {
                        val compiledId = compiledParser?.getAttributeNameResource(index) ?: 0
                        val id = if (compiledId != 0) compiledId else {
                            context.resources.getIdentifier(attribute, "attr", "android")
                        }
                        val enabled = when (raw) { "true" -> true; "false" -> false; else -> return null }
                        if (id == 0) return null
                        state += if (enabled) id else -id
                    }
                    else -> return null
                }
            }
            val ink = when (selector) {
                OwnedTextSelector.SECONDARY_LIGHT, OwnedTextSelector.SECONDARY_DARK ->
                    if (-android.R.attr.state_enabled in state) scheme.onSurface else scheme.onSurfaceVariant
                OwnedTextSelector.HIGHLIGHT_LIGHT -> scheme.onPrimaryContainer
                OwnedTextSelector.HIGHLIGHT_DARK, OwnedTextSelector.LINK -> scheme.primary
                OwnedTextSelector.LINK_INVERSE -> scheme.inversePrimary
                OwnedTextSelector.PRIMARY_FIXED_HIGHLIGHT -> scheme.primaryFixedDim
                else -> scheme.onSurface
            }
            states += state.toIntArray()
            colors += (ink and 0x00ffffff) or ((Color.alpha(ink) * alpha).roundToInt() shl 24)
        }
        if (colors.isEmpty()) return null
        return ColorStateList(states.toTypedArray(), colors.toIntArray())
    }

}

/** Explicit resource variant metadata survives APK resource-name collapsing. */
internal enum class OwnedTextSelector(val darkTheme: Boolean?) {
    PRIMARY_LIGHT(false), PRIMARY_DARK(true),
    SECONDARY_LIGHT(false), SECONDARY_DARK(true),
    DISABLE_ONLY_LIGHT(false), DISABLE_ONLY_DARK(true),
    HINT_LIGHT(false), HINT_DARK(true),
    HIGHLIGHT_LIGHT(false), HIGHLIGHT_DARK(true),
    LINK(null), LINK_INVERSE(null), PRIMARY_FIXED_HIGHLIGHT(null),
}

/** Captures the four text color channels before the inflater advances to the next element. */
internal class NativeXmlColorSources(context: Context, attrs: android.util.AttributeSet?, defStyleAttr: Int) {
    val ink: NativeXmlColorSource
    val hint: NativeXmlColorSource
    val link: NativeXmlColorSource
    val highlight: NativeXmlColorSource

    init {
        val attributes = R.styleable.core_ui_common_NativeXmlTextColors
        val values = context.obtainStyledAttributes(attrs, attributes, defStyleAttr, 0)
        var raw: TypedArray? = null
        try {
            raw = attrs?.let { context.resources.obtainAttributes(it, attributes) }
            val appearance = values.getResourceId(R.styleable.core_ui_common_NativeXmlTextColors_android_textAppearance, 0)
            val style = attrs?.styleAttribute ?: 0

            fun capture(attribute: Int, @StyleableRes index: Int): NativeXmlColorSource {
                // Reading without a theme preserves the identity of a direct ?attr across later binds.
                val value = raw?.peekValue(index)
                val directAttribute = if (value?.type == TypedValue.TYPE_ATTRIBUTE) value.data else 0
                val directResource = when {
                    directAttribute != 0 || value == null -> 0
                    value.resourceId != 0 -> value.resourceId
                    value.type == TypedValue.TYPE_REFERENCE -> value.data
                    else -> 0
                }
                val literal = if (value != null && directAttribute == 0 && directResource == 0) values.getColorStateList(index) else null
                return NativeXmlColorSource(defStyleAttr, attribute, style, appearance, directAttribute, directResource, literal)
            }
            ink = capture(android.R.attr.textColor, R.styleable.core_ui_common_NativeXmlTextColors_android_textColor)
            hint = capture(android.R.attr.textColorHint, R.styleable.core_ui_common_NativeXmlTextColors_android_textColorHint)
            link = capture(android.R.attr.textColorLink, R.styleable.core_ui_common_NativeXmlTextColors_android_textColorLink)
            highlight = capture(android.R.attr.textColorHighlight, R.styleable.core_ui_common_NativeXmlTextColors_android_textColorHighlight)
        } finally {
            raw?.recycle()
            values.recycle()
        }
    }
}

/** XML/style provenance for one channel. Only stable values survive inflation. */
internal class NativeXmlColorSource(
    private val defStyleAttr: Int,
    private val attribute: Int,
    private val styleResource: Int,
    private val appearance: Int,
    private val directAttribute: Int,
    private val directResource: Int,
    private val literal: ColorStateList?,
) {
    fun resolve(colors: NativeXmlTextColors): ColorStateList {
        val context = colors.context
        if (directAttribute != 0) colors.attribute(directAttribute)?.let { return it }
        if (directResource != 0) return colors.resource(directResource)
        literal?.let { return it }
        val defaultStyle = TypedValue().let {
            if (context.theme.resolveAttribute(defStyleAttr, it, true)) it.resourceId else 0
        }
        for (style in intArrayOf(resolveStyle(context, styleResource), defaultStyle)) {
            if (style != 0) colors.style(style, attribute)?.let { return it }
        }
        colors.attribute(attribute)?.let { return it }
        if (appearance != 0) colors.style(appearance, attribute)?.let { return it }
        val palette = colors.pageInk
        return when (attribute) {
            android.R.attr.textColorHint -> colors.role(palette, NativeTextInk.MUTED)
            android.R.attr.textColorLink -> ColorStateList.valueOf(palette.accent)
            android.R.attr.textColorHighlight -> ColorStateList.valueOf(palette.selection)
            else -> colors.role(palette, NativeTextInk.CONTENT)
        }
    }

    private fun resolveStyle(context: Context, resource: Int): Int {
        if (resource == 0) return 0
        if (context.resources.getResourceTypeName(resource) != "attr") return resource
        val value = TypedValue()
        return if (context.theme.resolveAttribute(resource, value, true)) value.resourceId else 0
    }
}
