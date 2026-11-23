package app.smallthings.email.core.ui.theme.api

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.widget.TextView
import androidx.annotation.StyleRes
import smallthingz.ui.components.NativeButtonPalette
import smallthingz.ui.components.NativeColorScheme
import smallthingz.ui.components.NativeMaterialSwitchPalette
import smallthingz.ui.components.NativeTextStyle
import smallthingz.ui.controls.ControlPalette
import androidx.appcompat.R as AppCompatR
import com.google.android.material.R as MaterialR

/**
 * Maps the active application theme to the shared native controls.
 *
 * Resolve this from the screen's themed context, rather than the application context.
 * The XML theme remains the source of truth for light/dark, account and message overrides.
 */
fun Context.nativePalette(): ControlPalette {
    val attributes = intArrayOf(
        MaterialR.attr.colorSurface,
        MaterialR.attr.colorSurfaceContainer,
        MaterialR.attr.colorOnSurface,
        MaterialR.attr.colorOnSurfaceVariant,
        AppCompatR.attr.colorPrimary,
        MaterialR.attr.colorOnPrimary,
        MaterialR.attr.colorSecondaryContainer,
        MaterialR.attr.colorOutline,
    )
    val values = obtainStyledAttributes(attributes)
    return try {
        val dark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val background = if (dark) Color.BLACK else Color.WHITE
        val foreground = if (dark) Color.WHITE else Color.BLACK
        val surface = values.getColor(0, background)
        val content = values.getColor(2, foreground)
        ControlPalette(
            surface = surface,
            raised = values.getColor(1, surface),
            content = content,
            muted = values.getColor(3, content),
            accent = values.getColor(4, content),
            onAccent = values.getColor(5, surface),
            selection = values.getColor(6, surface),
            outline = values.getColor(7, content),
        )
    } finally {
        values.recycle()
    }
}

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

/** Tint for icons drawn on a source-theme secondary surface, such as account avatars. */
fun Context.nativeOnSecondaryColor(): Int {
    val values = obtainStyledAttributes(intArrayOf(MaterialR.attr.colorOnSecondary))
    return try {
        val dark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        values.getColor(0, if (dark) 0xFF003352.toInt() else Color.WHITE)
    } finally {
        values.recycle()
    }
}

/** The source back-arrow vector, including automatic mirroring in RTL layouts. */
fun Context.nativeBackIcon(): Drawable = checkNotNull(getDrawable(R.drawable.native_ic_arrow_back)).mutate()

/** Uses the same semantic roles as the source Material button colors. */
fun Context.nativeButtonPalette(): NativeButtonPalette {
    val controls = nativePalette()
    val values = obtainStyledAttributes(
        intArrayOf(
            MaterialR.attr.colorSurfaceContainerLow,
            MaterialR.attr.colorSecondaryContainer,
            MaterialR.attr.colorOnSecondaryContainer,
            MaterialR.attr.colorErrorContainer,
            MaterialR.attr.colorOnErrorContainer,
            MaterialR.attr.colorSurfaceContainerHigh,
        ),
    )
    return try {
        NativeButtonPalette(
            accent = controls.accent,
            onAccent = controls.onAccent,
            content = controls.content,
            muted = controls.muted,
            quietSurface = values.getColor(0, controls.surface),
            tonalSurface = values.getColor(1, controls.selection),
            onTonal = values.getColor(2, controls.content),
            errorSurface = values.getColor(3, controls.surface),
            onError = values.getColor(4, controls.content),
            raisedSurface = values.getColor(5, controls.raised),
        )
    } finally {
        values.recycle()
    }
}

/** Keeps enabled, disabled and checked switch colors tied to the active source theme. */
fun Context.nativeSwitchPalette(): NativeMaterialSwitchPalette {
    val controls = nativePalette()
    val values = obtainStyledAttributes(intArrayOf(MaterialR.attr.colorSurfaceContainerHighest))
    return try {
        NativeMaterialSwitchPalette(
            surface = controls.surface,
            onSurface = controls.content,
            primary = controls.accent,
            onPrimary = controls.onAccent,
            outline = controls.outline,
            surfaceContainerHighest = values.getColor(0, controls.raised),
        )
    } finally {
        values.recycle()
    }
}

/** Source informational container tone, retained after removing the Compose color scheme. */
fun Context.nativeInfoContainerColor(): Int =
    if (Color.luminance(nativePalette().surface) < 0.5f) 0xFF262C40.toInt() else 0xFFF0F8FF.toInt()

fun Context.nativeErrorColor(): Int {
    val values = obtainStyledAttributes(intArrayOf(AppCompatR.attr.colorError))
    return try {
        values.getColor(0, 0xFFBA1A1A.toInt())
    } finally {
        values.recycle()
    }
}


/**
 * Full native semantic scheme for components requiring more than the compact control palette.
 * Every source-theme color role is resolved together, including explicit light/dark overrides.
 */
fun Context.nativeColorScheme(): NativeColorScheme {
    val controls = nativePalette()
    val base = NativeColorScheme.resolve(this, Color.luminance(controls.surface) < 0.5f)
    val values = obtainStyledAttributes(
        intArrayOf(
            AppCompatR.attr.colorPrimary,
            MaterialR.attr.colorOnPrimary,
            MaterialR.attr.colorPrimaryContainer,
            MaterialR.attr.colorOnPrimaryContainer,
            MaterialR.attr.colorPrimaryInverse,
            MaterialR.attr.colorSecondary,
            MaterialR.attr.colorOnSecondary,
            MaterialR.attr.colorSecondaryContainer,
            MaterialR.attr.colorOnSecondaryContainer,
            MaterialR.attr.colorTertiary,
            MaterialR.attr.colorOnTertiary,
            MaterialR.attr.colorTertiaryContainer,
            MaterialR.attr.colorOnTertiaryContainer,
            android.R.attr.colorBackground,
            MaterialR.attr.colorOnBackground,
            MaterialR.attr.colorSurface,
            MaterialR.attr.colorOnSurface,
            MaterialR.attr.colorSurfaceVariant,
            MaterialR.attr.colorOnSurfaceVariant,
            MaterialR.attr.colorSurfaceInverse,
            MaterialR.attr.colorOnSurfaceInverse,
            AppCompatR.attr.colorError,
            MaterialR.attr.colorOnError,
            MaterialR.attr.colorErrorContainer,
            MaterialR.attr.colorOnErrorContainer,
            MaterialR.attr.colorOutline,
            MaterialR.attr.colorOutlineVariant,
            MaterialR.attr.colorSurfaceBright,
            MaterialR.attr.colorSurfaceDim,
            MaterialR.attr.colorSurfaceContainer,
            MaterialR.attr.colorSurfaceContainerHigh,
            MaterialR.attr.colorSurfaceContainerHighest,
            MaterialR.attr.colorSurfaceContainerLow,
            MaterialR.attr.colorSurfaceContainerLowest,
            MaterialR.attr.colorPrimaryFixed,
            MaterialR.attr.colorPrimaryFixedDim,
            MaterialR.attr.colorOnPrimaryFixed,
            MaterialR.attr.colorOnPrimaryFixedVariant,
            MaterialR.attr.colorSecondaryFixed,
            MaterialR.attr.colorSecondaryFixedDim,
            MaterialR.attr.colorOnSecondaryFixed,
            MaterialR.attr.colorOnSecondaryFixedVariant,
            MaterialR.attr.colorTertiaryFixed,
            MaterialR.attr.colorTertiaryFixedDim,
            MaterialR.attr.colorOnTertiaryFixed,
            MaterialR.attr.colorOnTertiaryFixedVariant,
        ),
    )
    return try {
        base.copy(
            primary = values.getColor(0, base.primary),
            onPrimary = values.getColor(1, base.onPrimary),
            primaryContainer = values.getColor(2, base.primaryContainer),
            onPrimaryContainer = values.getColor(3, base.onPrimaryContainer),
            inversePrimary = values.getColor(4, base.inversePrimary),
            secondary = values.getColor(5, base.secondary),
            onSecondary = values.getColor(6, base.onSecondary),
            secondaryContainer = values.getColor(7, base.secondaryContainer),
            onSecondaryContainer = values.getColor(8, base.onSecondaryContainer),
            tertiary = values.getColor(9, base.tertiary),
            onTertiary = values.getColor(10, base.onTertiary),
            tertiaryContainer = values.getColor(11, base.tertiaryContainer),
            onTertiaryContainer = values.getColor(12, base.onTertiaryContainer),
            background = values.getColor(13, base.background),
            onBackground = values.getColor(14, base.onBackground),
            surface = values.getColor(15, base.surface),
            onSurface = values.getColor(16, base.onSurface),
            surfaceVariant = values.getColor(17, base.surfaceVariant),
            onSurfaceVariant = values.getColor(18, base.onSurfaceVariant),
            inverseSurface = values.getColor(19, base.inverseSurface),
            inverseOnSurface = values.getColor(20, base.inverseOnSurface),
            error = values.getColor(21, base.error),
            onError = values.getColor(22, base.onError),
            errorContainer = values.getColor(23, base.errorContainer),
            onErrorContainer = values.getColor(24, base.onErrorContainer),
            outline = values.getColor(25, base.outline),
            outlineVariant = values.getColor(26, base.outlineVariant),
            surfaceBright = values.getColor(27, base.surfaceBright),
            surfaceDim = values.getColor(28, base.surfaceDim),
            surfaceContainer = values.getColor(29, base.surfaceContainer),
            surfaceContainerHigh = values.getColor(30, base.surfaceContainerHigh),
            surfaceContainerHighest = values.getColor(31, base.surfaceContainerHighest),
            surfaceContainerLow = values.getColor(32, base.surfaceContainerLow),
            surfaceContainerLowest = values.getColor(33, base.surfaceContainerLowest),
            primaryFixed = values.getColor(34, base.primaryFixed),
            primaryFixedDim = values.getColor(35, base.primaryFixedDim),
            onPrimaryFixed = values.getColor(36, base.onPrimaryFixed),
            onPrimaryFixedVariant = values.getColor(37, base.onPrimaryFixedVariant),
            secondaryFixed = values.getColor(38, base.secondaryFixed),
            secondaryFixedDim = values.getColor(39, base.secondaryFixedDim),
            onSecondaryFixed = values.getColor(40, base.onSecondaryFixed),
            onSecondaryFixedVariant = values.getColor(41, base.onSecondaryFixedVariant),
            tertiaryFixed = values.getColor(42, base.tertiaryFixed),
            tertiaryFixedDim = values.getColor(43, base.tertiaryFixedDim),
            onTertiaryFixed = values.getColor(44, base.onTertiaryFixed),
            onTertiaryFixedVariant = values.getColor(45, base.onTertiaryFixedVariant),
            surfaceTint = controls.accent,
        )
    } finally {
        values.recycle()
    }
}
