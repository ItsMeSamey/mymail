package app.smallthings.email.core.ui.theme.api

import smallthingz.ui.components.NativeToolbarStyle
import smallthingz.ui.graphics.NoiseDrawable
import android.view.View
import android.content.Context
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
        appearance = NativeUiAppearance.Default,
        colors = colors,
        textDensity = Density(this),
        fontResolver = createFontFamilyResolver(this),
        darkTheme = darkTheme,
    )
}


/** Toolbar owners that assign title ink synchronously must publish the matching fill in the same frame. */
class ImmediateToolbarBackdrop(private val view: View) {
    private var drawable: NoiseDrawable? = null
    private var colors: NativeColorScheme? = null
    private var style: NativeToolbarStyle? = null

    fun bind(ui: ReverbUiEnvironment) {
        val toolbar = ui.appearance.toolbars
        if (colors == ui.colors && style == toolbar) return
        // Use the palette's background-grain intensity with the toolbar's own seed.
        val recipe = ui.appearance.backdrops.copy(windowGrainSeed = toolbar.grainSeed)
        val paint = drawable ?: recipe.windowBackground(ui.colors).also {
            drawable = it
            view.background = it
        }
        recipe.bindWindowBackground(paint, ui.colors)
        paint.setBackgroundColor(toolbar.backgroundColor(ui.colors))
        colors = ui.colors
        style = toolbar
    }
}
