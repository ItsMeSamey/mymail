package app.smallthings.email.core.ui.theme.api

import android.content.Context
import android.graphics.Color
import smallthingz.ui.components.NativeColorScheme
import smallthingz.ui.components.NativeUiAppearance
import smallthingz.ui.text.font.FontFamily
import smallthingz.ui.text.font.createFontFamilyResolver
import smallthingz.ui.unit.Density

/** Immutable appearance and current metrics for one app-themed window's retained native content. */
class ReverbUiEnvironment internal constructor(
    val appearance: NativeUiAppearance,
    val colors: NativeColorScheme,
    val textDensity: Density,
    val fontResolver: FontFamily.Resolver,
    val darkTheme: Boolean,
)

/**
 * Resolves the Reverb appearance from the actual app-themed Activity or sheet window context.
 * The active theme surface reflects explicit app light/dark choices as well as follow-system.
 * It selects the native scheme's mode; legacy Material colors are not copied into that scheme.
 *
 * Keep the appearance and controls for their logical owner's lifetime. On palette changes,
 * resolve a new environment and bind its colors to the existing controls without replacing
 * editors, drafts, selection or open sheets. On font/display changes, also use the new
 * [ReverbUiEnvironment.textDensity] and [ReverbUiEnvironment.fontResolver] in supported
 * typography bindings. The window's real font scale is preserved.
 */
fun Context.reverbUiEnvironment(): ReverbUiEnvironment {
    val appearance = NativeUiAppearance.Default
    val darkTheme = Color.luminance(nativePalette().surface) < 0.5f
    return ReverbUiEnvironment(
        appearance = appearance,
        colors = appearance.resolveColorScheme(this, darkTheme),
        textDensity = Density(this),
        fontResolver = createFontFamilyResolver(this),
        darkTheme = darkTheme,
    )
}
