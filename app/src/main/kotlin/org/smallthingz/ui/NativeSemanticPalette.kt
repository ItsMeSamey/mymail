// Modified for MyMail from SmallThingz/native-ui-components 7344e44, Apache-2.0.
package org.smallthingz.ui

import android.content.Context
import smallthingz.ui.components.NativeColorScheme

/** Kotlin UI owns dynamic color resolution and the selected surface preset. */
class NativeSemanticPalette private constructor(private val colors: NativeColorScheme) {
    val primary: Int get() = colors.primary
    val onPrimary: Int get() = colors.onPrimary
    val primaryContainer: Int get() = colors.primaryContainer
    val onPrimaryContainer: Int get() = colors.onPrimaryContainer
    val inversePrimary: Int get() = colors.inversePrimary
    val secondary: Int get() = colors.secondary
    val onSecondary: Int get() = colors.onSecondary
    val secondaryContainer: Int get() = colors.secondaryContainer
    val onSecondaryContainer: Int get() = colors.onSecondaryContainer
    val tertiary: Int get() = colors.tertiary
    val onTertiary: Int get() = colors.onTertiary
    val tertiaryContainer: Int get() = colors.tertiaryContainer
    val onTertiaryContainer: Int get() = colors.onTertiaryContainer
    val background: Int get() = colors.background
    val onBackground: Int get() = colors.onBackground
    val surface: Int get() = colors.surface
    val onSurface: Int get() = colors.onSurface
    val surfaceVariant: Int get() = colors.surfaceVariant
    val onSurfaceVariant: Int get() = colors.onSurfaceVariant
    val surfaceTint: Int get() = colors.surfaceTint
    val inverseSurface: Int get() = colors.inverseSurface
    val inverseOnSurface: Int get() = colors.inverseOnSurface
    val error: Int get() = colors.error
    val onError: Int get() = colors.onError
    val errorContainer: Int get() = colors.errorContainer
    val onErrorContainer: Int get() = colors.onErrorContainer
    val outline: Int get() = colors.outline
    val outlineVariant: Int get() = colors.outlineVariant
    val scrim: Int get() = colors.scrim
    val surfaceBright: Int get() = colors.surfaceBright
    val surfaceDim: Int get() = colors.surfaceDim
    val surfaceContainer: Int get() = colors.surfaceContainer
    val surfaceContainerHigh: Int get() = colors.surfaceContainerHigh
    val surfaceContainerHighest: Int get() = colors.surfaceContainerHighest
    val surfaceContainerLow: Int get() = colors.surfaceContainerLow
    val surfaceContainerLowest: Int get() = colors.surfaceContainerLowest
    val primaryFixed: Int get() = colors.primaryFixed
    val primaryFixedDim: Int get() = colors.primaryFixedDim
    val onPrimaryFixed: Int get() = colors.onPrimaryFixed
    val onPrimaryFixedVariant: Int get() = colors.onPrimaryFixedVariant
    val secondaryFixed: Int get() = colors.secondaryFixed
    val secondaryFixedDim: Int get() = colors.secondaryFixedDim
    val onSecondaryFixed: Int get() = colors.onSecondaryFixed
    val onSecondaryFixedVariant: Int get() = colors.onSecondaryFixedVariant
    val tertiaryFixed: Int get() = colors.tertiaryFixed
    val tertiaryFixedDim: Int get() = colors.tertiaryFixedDim
    val onTertiaryFixed: Int get() = colors.onTertiaryFixed
    val onTertiaryFixedVariant: Int get() = colors.onTertiaryFixedVariant
    val pageDisabledContent get() = midpoint(background, onSurfaceVariant)
    val settingsDisabledContent get() = midpoint(surfaceContainerHigh, onSurfaceVariant)
    val pageSelection get() = primaryContainer
    val settingsSelection get() = primary

    companion object {
        private fun midpoint(a: Int, b: Int) = (a or b) - (((a xor b) and 0xfefefefe.toInt()) ushr 1)

        @JvmStatic fun resolve(context: Context, dark: Boolean) =
            NativeSemanticPalette(NativeSurfaceMaterial.scheme(context, dark))
    }
}
