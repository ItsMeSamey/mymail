@file:JvmName("NativeSemanticColorsKt")
@file:JvmMultifileClass

package app.smallthings.email.core.ui.theme.api

import android.content.Context
import android.util.TypedValue
import androidx.appcompat.R as AppCompatR
import app.smallthings.email.android.R
import org.smallthingz.ui.NativeSemanticPalette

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
    nativeSemanticThemeColor(attribute) { context.nativeSemanticPalette() }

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
