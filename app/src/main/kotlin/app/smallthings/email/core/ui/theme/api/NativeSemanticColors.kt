package app.smallthings.email.core.ui.theme.api

import app.smallthings.email.android.R

import android.content.Context
import android.util.TypedValue
import androidx.appcompat.R as AppCompatR
import kotlin.math.min
import kotlin.math.pow
import org.smallthingz.ui.NativeSemanticPalette
import smallthingz.ui.graphics.hct.Cam16Color

/** Semantic foreground/container pairs computed by the pinned native UI color engine. */
data class NativeColorRoles(
    val accent: Int,
    val onAccent: Int,
    val accentContainer: Int,
    val onAccentContainer: Int,
)

/**
 * Keeps the existing swipe role tones while using the native library's HCT solver.
 * Its float CAM16 model can round differently from the retired double-precision implementation.
 */
fun nativeColorRoles(color: Int, isLight: Boolean): NativeColorRoles {
    val source = Cam16Color.fromArgb(color)
    fun tone(value: Float) = Cam16Color.toneToArgb(source.hue, source.chroma, value)
    return if (isLight) {
        NativeColorRoles(tone(40f), tone(100f), tone(90f), tone(10f))
    } else {
        NativeColorRoles(tone(80f), tone(20f), tone(30f), tone(90f))
    }
}

/** Honors the explicitly themed window, including light windows on a dark system. */
fun nativeColorRoles(context: Context, color: Int): NativeColorRoles {
    val value = TypedValue()
    val resolved = context.theme.resolveAttribute(AppCompatR.attr.isLightTheme, value, true)
    val isLight = if (resolved && value.type == TypedValue.TYPE_INT_BOOLEAN) value.data != 0 else true
    return nativeColorRoles(color, isLight)
}

/** Moves hue at most 15 degrees toward the other color, retaining source chroma and L*. */
fun nativeHarmonize(color: Int, towards: Int): Int {
    val source = Cam16Color.fromArgb(color)
    val target = Cam16Color.fromArgb(towards)
    val clockwise = normalizedHue(target.hue - source.hue)
    val distance = min(clockwise, 360f - clockwise)
    val direction = if (clockwise <= 180f) 1f else -1f
    val hue = normalizedHue(source.hue + min(distance * 0.5f, 15f) * direction)
    return Cam16Color.toneToArgb(hue, source.chroma, lightness(color))
}

fun nativeHarmonizeWithPrimary(context: Context, color: Int): Int =
    nativeHarmonize(color, context.nativeColorScheme().primary)

/**
 * Adapt existing semantic-attribute callers to the same library-owned roles as native controls.
 * Unknown/custom attributes retain their resource lookup and caller-supplied fallback.
 */
fun nativeThemeColor(context: Context, attribute: Int, fallback: Int): Int {
    nativeSemanticThemeColor(context, attribute)?.let { return it }
    val value = TypedValue()
    return if (context.theme.resolveAttribute(attribute, value, true)) resolvedColor(context, value) else fallback
}

/** Recognizes native scalar roles without flattening an unknown attribute's stateful resource. */
fun nativeSemanticThemeColor(context: Context, attribute: Int): Int? =
    nativeSemanticThemeColor(attribute) { NativeSemanticPalette.resolve(context, context.nativeThemeIsDark()) }

/** Resolves the scheme only for an attribute mapped to a scalar native role. */
fun nativeSemanticThemeColor(attribute: Int, scheme: () -> NativeSemanticPalette): Int? =
    when (attribute) {
        AppCompatR.attr.colorPrimary -> scheme().primary
        R.attr.colorOnPrimary -> scheme().onPrimary
        R.attr.colorPrimaryContainer -> scheme().primaryContainer
        R.attr.colorOnPrimaryContainer -> scheme().onPrimaryContainer
        R.attr.colorPrimaryInverse -> scheme().inversePrimary
        R.attr.colorSecondary -> scheme().secondary
        R.attr.colorOnSecondary -> scheme().onSecondary
        R.attr.colorSecondaryContainer -> scheme().secondaryContainer
        R.attr.colorOnSecondaryContainer -> scheme().onSecondaryContainer
        R.attr.colorTertiary -> scheme().tertiary
        R.attr.colorOnTertiary -> scheme().onTertiary
        R.attr.colorTertiaryContainer -> scheme().tertiaryContainer
        R.attr.colorOnTertiaryContainer -> scheme().onTertiaryContainer
        android.R.attr.colorBackground -> scheme().background
        R.attr.colorOnBackground -> scheme().onBackground
        R.attr.colorSurface -> scheme().surface
        R.attr.colorOnSurface -> scheme().onSurface
        R.attr.colorSurfaceVariant -> scheme().surfaceVariant
        R.attr.colorOnSurfaceVariant -> scheme().onSurfaceVariant
        R.attr.colorSurfaceInverse -> scheme().inverseSurface
        R.attr.colorOnSurfaceInverse -> scheme().inverseOnSurface
        AppCompatR.attr.colorError -> scheme().error
        R.attr.colorOnError -> scheme().onError
        R.attr.colorErrorContainer -> scheme().errorContainer
        R.attr.colorOnErrorContainer -> scheme().onErrorContainer
        R.attr.colorOutline -> scheme().outline
        R.attr.colorOutlineVariant -> scheme().outlineVariant
        R.attr.colorSurfaceBright -> scheme().surfaceBright
        R.attr.colorSurfaceDim -> scheme().surfaceDim
        R.attr.colorSurfaceContainer -> scheme().surfaceContainer
        R.attr.colorSurfaceContainerHigh -> scheme().surfaceContainerHigh
        R.attr.colorSurfaceContainerHighest -> scheme().surfaceContainerHighest
        R.attr.colorSurfaceContainerLow -> scheme().surfaceContainerLow
        R.attr.colorSurfaceContainerLowest -> scheme().surfaceContainerLowest
        R.attr.colorPrimaryFixed -> scheme().primaryFixed
        R.attr.colorPrimaryFixedDim -> scheme().primaryFixedDim
        R.attr.colorOnPrimaryFixed -> scheme().onPrimaryFixed
        R.attr.colorOnPrimaryFixedVariant -> scheme().onPrimaryFixedVariant
        R.attr.colorSecondaryFixed -> scheme().secondaryFixed
        R.attr.colorSecondaryFixedDim -> scheme().secondaryFixedDim
        R.attr.colorOnSecondaryFixed -> scheme().onSecondaryFixed
        R.attr.colorOnSecondaryFixedVariant -> scheme().onSecondaryFixedVariant
        R.attr.colorTertiaryFixed -> scheme().tertiaryFixed
        R.attr.colorTertiaryFixedDim -> scheme().tertiaryFixedDim
        R.attr.colorOnTertiaryFixed -> scheme().onTertiaryFixed
        R.attr.colorOnTertiaryFixedVariant -> scheme().onTertiaryFixedVariant
        else -> null
    }

private fun resolvedColor(context: Context, value: TypedValue): Int =
    if (value.resourceId != 0) context.getColor(value.resourceId) else value.data

private fun normalizedHue(value: Float): Float = ((value % 360f) + 360f) % 360f

/** CIE L* from linear sRGB luminance; alpha does not affect opaque semantic color roles. */
private fun lightness(color: Int): Float {
    fun linear(channel: Int): Double {
        val encoded = channel / 255.0
        return if (encoded <= 0.040449936) encoded / 12.92 else ((encoded + 0.055) / 1.055).pow(2.4)
    }
    val luminance = 0.2126 * linear((color ushr 16) and 255) +
        0.7152 * linear((color ushr 8) and 255) +
        0.0722 * linear(color and 255)
    val lightness = if (luminance > 216.0 / 24389.0) {
        116.0 * Math.cbrt(luminance) - 16.0
    } else {
        (24389.0 / 27.0) * luminance
    }
    return lightness.toFloat()
}
