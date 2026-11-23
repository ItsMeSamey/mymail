package app.smallthings.email.core.ui.nativeui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.util.TypedValue
import androidx.annotation.StyleableRes
import app.smallthings.email.compat.core.ui.nativeui.common.R
import app.smallthings.email.compat.core.ui.legacy.theme2.common.R as ThemeColorsR
import app.smallthings.email.core.ui.theme.api.nativeColorScheme
import app.smallthings.email.core.ui.theme.api.nativeSemanticThemeColor
import kotlin.math.roundToInt
import org.xmlpull.v1.XmlPullParser
import smallthingz.ui.components.NativeUiAppearance
import smallthingz.ui.components.NativeTextRole
import smallthingz.ui.controls.ControlPalette
import smallthingz.ui.controls.ControlStyle

/** Keeps color provenance until binding; resource IDs, never resolved RGB, identify owned selectors. */
internal object NativeXmlTextColors {
    private const val ANDROID = "http://schemas.android.com/apk/res/android"

    fun role(context: Context, palette: ControlPalette, role: NativeTextRole): ColorStateList {
        val ink = when (role) {
            NativeTextRole.CONTENT -> palette.content
            NativeTextRole.MUTED -> palette.muted
            NativeTextRole.ACCENT -> palette.accent
            NativeTextRole.ON_ACCENT -> palette.onAccent
        }
        return ControlStyle(context, palette).foregroundStates(ink, ink)
    }

    fun attribute(context: Context, attribute: Int, depth: Int = 0): ColorStateList? {
        if (depth >= 16) return null
        nativeSemanticThemeColor(context, attribute)?.let { return ColorStateList.valueOf(it) }
        val value = TypedValue()
        if (!context.theme.resolveAttribute(attribute, value, false)) return null
        if (value.type == TypedValue.TYPE_ATTRIBUTE && value.data == attribute) return null
        return fromValue(context, value, depth + 1)
    }

    fun style(context: Context, style: Int, attribute: Int = android.R.attr.textColor): ColorStateList? {
        // An empty theme preserves unresolved semantic attributes and inherited style precedence.
        val values = context.resources.newTheme().obtainStyledAttributes(style, intArrayOf(attribute))
        return try {
            values.peekValue(0)?.let { fromValue(context, it) }
        } finally {
            values.recycle()
        }
    }

    private fun fromValue(context: Context, value: TypedValue, depth: Int = 0): ColorStateList? = when {
        value.type == TypedValue.TYPE_ATTRIBUTE -> attribute(context, value.data, depth + 1)
        value.resourceId != 0 -> resource(context, value.resourceId)
        value.type == TypedValue.TYPE_REFERENCE && value.data != 0 -> resource(context, value.data)
        value.type in TypedValue.TYPE_FIRST_COLOR_INT..TypedValue.TYPE_LAST_COLOR_INT -> ColorStateList.valueOf(value.data)
        else -> null
    }

    fun resource(context: Context, resource: Int): ColorStateList {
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
            context.resources.getXml(resource).use { parser ->
                projectOwnedSelector(context, selector, parser)?.let { return it }
            }
        }
        return context.getColorStateList(resource)
    }

    /**
     * Project only these app-owned selector contracts. Their item ordering, state specs and
     * alpha remain in XML; an unexpected new form stays with Android's original inflater.
     */
    internal fun projectOwnedSelector(context: Context, selector: OwnedTextSelector, parser: XmlPullParser): ColorStateList? {
        // These existing resources name an explicit light/dark variant. Themes swap
        // them for inverse text; do not accidentally project both to the window's ink.
        val scheme = selector.darkTheme?.let {
            NativeUiAppearance.Default.resolveColorScheme(context, it)
        } ?: context.nativeColorScheme()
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
                        val id = context.resources.getIdentifier(attribute, "attr", "android")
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

/** Records XML/style provenance without retaining the inflater's AttributeSet/parser. */
internal class NativeXmlColorSource(
    context: Context,
    attrs: android.util.AttributeSet?,
    private val defStyleAttr: Int,
    private val attribute: Int,
) {
    @StyleableRes
    private val valueIndex = when (attribute) {
        android.R.attr.textColor -> R.styleable.core_ui_common_NativeXmlTextColors_android_textColor
        android.R.attr.textColorHint -> R.styleable.core_ui_common_NativeXmlTextColors_android_textColorHint
        android.R.attr.textColorLink -> R.styleable.core_ui_common_NativeXmlTextColors_android_textColorLink
        android.R.attr.textColorHighlight -> R.styleable.core_ui_common_NativeXmlTextColors_android_textColorHighlight
        else -> error("Unsupported XML text color attribute")
    }
    private val styleResource = attrs?.styleAttribute ?: 0
    private val appearance: Int
    private val directAttribute: Int
    private val directResource: Int
    private val literal: ColorStateList?

    init {
        val values = context.obtainStyledAttributes(attrs, R.styleable.core_ui_common_NativeXmlTextColors, defStyleAttr, 0)
        val raw = attrs?.let { context.resources.obtainAttributes(it, intArrayOf(attribute)) }
        try {
            appearance = values.getResourceId(R.styleable.core_ui_common_NativeXmlTextColors_android_textAppearance, 0)
            // XmlBlock.getAttributeResourceValue excludes TYPE_ATTRIBUTE. Read without a theme
            // so ?attr identity survives instead of freezing its currently resolved RGB value.
            val value = raw?.peekValue(0)
            directAttribute = if (value?.type == TypedValue.TYPE_ATTRIBUTE) value.data else 0
            directResource = when {
                directAttribute != 0 -> 0
                value == null -> 0
                value.resourceId != 0 -> value.resourceId
                value.type == TypedValue.TYPE_REFERENCE -> value.data
                else -> 0
            }
            literal = if (value != null && directAttribute == 0 && directResource == 0) values.getColorStateList(valueIndex) else null
        } finally {
            raw?.recycle()
            values.recycle()
        }
    }

    fun resolve(context: Context): ColorStateList {
        if (directAttribute != 0) NativeXmlTextColors.attribute(context, directAttribute)?.let { return it }
        if (directResource != 0) return NativeXmlTextColors.resource(context, directResource)
        literal?.let { return it }
        val defaultStyle = TypedValue().let {
            if (context.theme.resolveAttribute(defStyleAttr, it, true)) it.resourceId else 0
        }
        for (style in intArrayOf(resolveStyle(context, styleResource), defaultStyle)) {
            if (style != 0) NativeXmlTextColors.style(context, style, attribute)?.let { return it }
        }
        NativeXmlTextColors.attribute(context, attribute)?.let { return it }
        if (appearance != 0) NativeXmlTextColors.style(context, appearance, attribute)?.let { return it }
        val palette = context.nativeColorScheme().pageControls
        return when (attribute) {
            android.R.attr.textColorHint -> NativeXmlTextColors.role(context, palette, NativeTextRole.MUTED)
            android.R.attr.textColorLink -> ColorStateList.valueOf(palette.accent)
            android.R.attr.textColorHighlight -> ColorStateList.valueOf(palette.selection)
            else -> NativeXmlTextColors.role(context, palette, NativeTextRole.CONTENT)
        }
    }

    private fun resolveStyle(context: Context, resource: Int): Int {
        if (resource == 0) return 0
        if (context.resources.getResourceTypeName(resource) != "attr") return resource
        val value = TypedValue()
        return if (context.theme.resolveAttribute(resource, value, true)) value.resourceId else 0
    }
}
