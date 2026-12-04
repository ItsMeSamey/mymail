package app.smallthings.email.core.ui.theme.api

import android.content.Context
import android.widget.TextView
import androidx.annotation.StyleRes
import smallthingz.ui.components.NativeButtonPalette
import smallthingz.ui.components.NativeColorScheme
import smallthingz.ui.components.NativeTextStyle
import smallthingz.ui.components.NativeUiAppearance
import smallthingz.ui.controls.ControlPalette

/**
 * The pinned library owns dynamic system colors and its pre-Android-12 fallback.
 * Resolve again for the current window; never overwrite its roles with legacy XML colors.
 */
fun Context.nativeColorScheme(): NativeColorScheme =
    NativeUiAppearance.Default.resolveColorScheme(this, nativeThemeIsDark())

/** Page controls share the library's own semantic role mapping. */
fun Context.nativePalette(): ControlPalette = nativeColorScheme().pageControls

/** Copies measured source text metrics when adapting an existing XML layout. */
fun TextView.nativeTextStyle(): NativeTextStyle {
    val scaledDensity = resources.displayMetrics.scaledDensity
    return NativeTextStyle(
        sizeSp = textSize / scaledDensity,
        lineHeightSp = lineHeight / scaledDensity,
        weight = typeface?.weight ?: 400,
        letterSpacing = letterSpacing,
        includeFontPadding = includeFontPadding,
        italic = typeface?.isItalic == true,
    )
}

/** Resolves an existing text appearance without introducing a second typography scale. */
fun Context.nativeTextStyle(@StyleRes textAppearance: Int): NativeTextStyle =
    TextView(this).apply { setTextAppearance(textAppearance) }.nativeTextStyle()

fun Context.nativeButtonPalette(): NativeButtonPalette = nativeColorScheme().buttonPalette
