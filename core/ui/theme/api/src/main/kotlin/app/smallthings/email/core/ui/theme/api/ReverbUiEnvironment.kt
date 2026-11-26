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

private val blackPageAppearance = NativeUiAppearance.Default.run {
    copy(backdrops = backdrops.copy(pageGrainSeed = null, windowGrainSeed = null))
}

/** Keep the shared AMOLED backdrop pixel-black while preserving raised surfaces and controls. */
fun NativeColorScheme.emailWindowAppearance(darkTheme: Boolean): NativeUiAppearance =
    if (darkTheme && background == Color.BLACK && surface == Color.BLACK) blackPageAppearance else NativeUiAppearance.Default

/**
 * Resolves the Reverb appearance from the actual app-themed Activity or sheet window context.
 * The window's explicit light/dark choice selects the native scheme's mode.
 * System dynamic colors and fallback roles remain owned by the native library.
 *
 * Keep the appearance and controls for their logical owner's lifetime. On palette changes,
 * resolve a new environment and bind its colors to the existing controls without replacing
 * editors, drafts, selection or open sheets. On font/display changes, also use the new
 * [ReverbUiEnvironment.textDensity] and [ReverbUiEnvironment.fontResolver] in supported
 * typography bindings. The window's real font scale is preserved.
 */
fun Context.reverbUiEnvironment(): ReverbUiEnvironment {
    val darkTheme = nativeThemeIsDark()
    val colors = NativeUiAppearance.Default.resolveColorScheme(this, darkTheme)
    return ReverbUiEnvironment(
        appearance = colors.emailWindowAppearance(darkTheme),
        colors = colors,
        textDensity = Density(this),
        fontResolver = createFontFamilyResolver(this),
        darkTheme = darkTheme,
    )
}
