package app.smallthings.email.core.ui.theme.api

import app.smallthings.email.android.R

import org.smallthingz.ui.NativeReaderPalette
import android.content.Context
import android.content.res.Configuration
import android.graphics.drawable.Drawable
import android.util.TypedValue
import android.widget.TextView
import androidx.annotation.StyleRes
import androidx.appcompat.R as AppCompatR
import smallthingz.ui.components.NativeButtonPalette
import smallthingz.ui.components.NativeColorScheme
import smallthingz.ui.components.NativeFeedbackTone
import smallthingz.ui.components.NativeMaterialSwitchPalette
import smallthingz.ui.components.NativeTextStyle
import smallthingz.ui.components.NativeUiAppearance
import smallthingz.ui.controls.ControlPalette

/** Honor the window's explicit theme before falling back to its configuration. */
fun Context.nativeThemeIsDark(): Boolean {
    val value = TypedValue()
    fun resolves(attribute: Int) = theme.resolveAttribute(attribute, value, true) &&
        value.type == TypedValue.TYPE_INT_BOOLEAN
    if (resolves(AppCompatR.attr.isLightTheme) || resolves(android.R.attr.isLightTheme)) {
        return value.data == 0
    }
    return resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
        Configuration.UI_MODE_NIGHT_YES
}

/**
 * The pinned library owns dynamic system colors and its pre-Android-12 fallback.
 * Resolve again for the current window; never overwrite its roles with legacy XML colors.
 */
fun Context.nativeColorScheme(): NativeColorScheme =
    NativeUiAppearance.Default.resolveColorScheme(this, nativeThemeIsDark())

/** Snapshot the app-selected window before a reader projection moves to its worker. */
internal fun Context.nativeReaderPalette(): NativeReaderPalette =
    NativeReaderPalette.resolve(this, nativeThemeIsDark())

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

/** The paired foreground for the native scheme's secondary role. */
fun Context.nativeOnSecondaryColor(): Int = nativeColorScheme().onSecondary

/** The source back-arrow vector, including automatic mirroring in RTL layouts. */
fun Context.nativeBackIcon(): Drawable = checkNotNull(getDrawable(R.drawable.ic_arrow_back)).mutate()

/** A crisp shared vector for native dropdown indicators. */
fun Context.nativeExpandMoreIcon(): Drawable = checkNotNull(getDrawable(R.drawable.ic_expand_more)).mutate()

fun Context.nativeButtonPalette(): NativeButtonPalette = nativeColorScheme().buttonPalette

fun Context.nativeSwitchPalette(): NativeMaterialSwitchPalette = nativeColorScheme().switchPalette

/** Use with the same feedback recipe's INFO inkColor. */
fun Context.nativeInfoContainerColor(): Int =
    NativeUiAppearance.Default.groupSurfaces.feedback.fillColor(nativeColorScheme(), NativeFeedbackTone.INFO)

fun Context.nativeErrorColor(): Int = nativeColorScheme().error
