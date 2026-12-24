// Modified for MyMail from SmallThingz/native-ui-components 7344e44, Apache-2.0.
package org.smallthingz.ui

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Shader
import android.graphics.Color
import androidx.core.graphics.ColorUtils
import smallthingz.ui.components.NativeColorScheme
import smallthingz.ui.components.NativeUiAppearance
import android.util.TypedValue
import kotlin.math.roundToInt

/** Native action colors and a process-shared repeating material for Android Canvas adapters. */
object NativeSurfaceMaterial {
    const val NEUTRAL_FILL = 0
    const val NEUTRAL_INK = 1
    const val FILLED_FILL = 2
    const val FILLED_INK = 3
    const val DIVIDER = 4
    const val MUTED_INK = 5
    internal const val ERROR_FILL = 13
    internal const val ERROR_INK = 14

    internal const val PAGE_FILL = 6
    internal const val PAGE_INK = 7
    internal const val OUTLINE_VARIANT = 8
    internal const val TERTIARY = 9
    const val OUTLINE = 10
    const val TONAL_FILL = 11
    const val TONAL_INK = 12

    private data class WindowColors(val configuration: Configuration, val dark: Boolean, val scheme: NativeColorScheme)
    private val windows = java.util.WeakHashMap<Context, WindowColors>()

    internal fun scheme(context: Context, dark: Boolean): NativeColorScheme = synchronized(windows) {
        val config = context.resources.configuration
        windows[context]?.takeIf { it.dark == dark && it.configuration == config }?.scheme
            ?: NativeUiAppearance.Default.resolveColorScheme(context, dark).also {
                windows[context] = WindowColors(Configuration(config), dark, it)
            }
    }

    private val grain by lazy {
        val side = 128
        val pixels = IntArray(side * side)
        fillGrainStrip(0x52455642, pixels)
        val tile = Bitmap.createBitmap(pixels, side, side, Bitmap.Config.ARGB_8888)
        BitmapShader(tile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
    }

    /** Immutable shared shader. Anchor and scale it through the drawing Canvas. */
    @JvmStatic fun grainShader(): BitmapShader = grain
    @JvmStatic fun foregroundGrainAlpha(dark: Boolean): Int = if (dark) 128 else 51
    /** A host may provide its explicit light/dark theme attribute, e.g. AppCompat's isLightTheme. */
    @JvmStatic fun isDark(context: Context, lightThemeAttribute: Int): Boolean {
        if (lightThemeAttribute != android.R.attr.isLightTheme) {
            val value = TypedValue()
            if (context.theme.resolveAttribute(lightThemeAttribute, value, true) &&
                value.type == TypedValue.TYPE_INT_BOOLEAN) return value.data == 0
        }
        return isDark(context)
    }

    @JvmStatic fun isDark(context: Context): Boolean {
        val value = TypedValue()
        if (context.theme.resolveAttribute(android.R.attr.isLightTheme, value, true) &&
            value.type == TypedValue.TYPE_INT_BOOLEAN) return value.data == 0
        return context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    }

    @JvmStatic fun color(context: Context, dark: Boolean, role: Int): Int = with(scheme(context, dark)) {
        when (role) {
            NEUTRAL_FILL -> field
            NEUTRAL_INK -> onSurface
            FILLED_FILL -> primary
            FILLED_INK -> onPrimary
            DIVIDER -> border
            MUTED_INK -> onSurfaceVariant
            PAGE_FILL -> background
            PAGE_INK -> onBackground
            OUTLINE_VARIANT -> outlineVariant
            TERTIARY -> tertiary
            OUTLINE -> outline
            TONAL_FILL -> secondaryContainer
            TONAL_INK -> onSecondaryContainer
            ERROR_FILL -> errorContainer
            ERROR_INK -> onErrorContainer
            else -> Color.TRANSPARENT
        }
    }

    data class TextMetrics(val sizePx: Float, val lineHeightPxF: Float) {
        val lineHeightPx: Int get() = lineHeightPxF.roundToInt()
    }

    /** Resolve when density or font scale changes, then share the result among all visible rows. */
    @JvmStatic fun textMetrics(context: Context, sizeSp: Float, lineSp: Float): TextMetrics {
        val metrics = app.smallthings.email.core.ui.nativeui.mailTextMetrics(context, sizeSp, lineSp)
        return TextMetrics(metrics.fontSizePx, metrics.lineHeightPx)
    }

    internal fun fillGrainStrip(state: Int, pixels: IntArray): Int {
        var seed = state
        for (i in pixels.indices) {
            seed = seed xor (seed shl 13)
            seed = seed xor (seed ushr 17)
            seed = seed xor (seed shl 5)
            val sample = (seed ushr 1) % 26
            pixels[i] = ((5 + sample % 13) shl 24) or (if (sample < 13) 0 else 0xffffff)
        }
        return seed
    }

    fun pageColor(context: Context, dark: Boolean): Int = color(context, dark, PAGE_FILL)
    internal fun pageGrainAlpha(dark: Boolean): Int = if (dark) 255 else 56

    /** Check the full range of painted grain, including both rounding extremes. */
    @JvmStatic fun pageInk(background: Int, grainAlpha: Int, preferred: Int): Long {
        if (Color.alpha(background) != 255) return preferred.toLong() and 0xffffffffL
        val alpha = (17 * grainAlpha.coerceIn(0, 255) + 254) / 255
        var low = Color.BLACK
        var high = Color.BLACK
        for (shift in 0..16 step 8) {
            val fill = ((background ushr shift) and 255) * (255 - alpha)
            low = low or ((fill / 255) shl shift)
            high = high or (((fill + 255 * alpha + 254) / 255) shl shift)
        }
        val lo = ColorUtils.calculateLuminance(low) + .05
        val hi = ColorUtils.calculateLuminance(high) + .05
        val ink = ColorUtils.calculateLuminance(preferred) + .05
        val foreground = when {
            Color.alpha(preferred) != 255 || lo / ink >= 4.5 || ink / hi >= 4.5 -> preferred
            lo / .05 >= 1.05 / hi -> Color.BLACK
            else -> Color.WHITE
        }
        return (high.toLong() shl 32) or (foreground.toLong() and 0xffffffffL)
    }

}

/** An immutable snapshot for generated content, links and transparent reader pages. */
data class NativeReaderPalette(
    val background: Int,
    val onBackground: Int,
    val onSurface: Int,
    val onSurfaceVariant: Int,
    val outlineVariant: Int,
    val primary: Int,
    val tertiary: Int,
    val pageGrainAlpha: Int,
) {
    /** High word is the brightest painted sample. Low word is the accessible foreground. */
    fun pageInk(): Long = NativeSurfaceMaterial.pageInk(background, pageGrainAlpha, onSurface)

    companion object {
        fun resolve(context: Context, dark: Boolean): NativeReaderPalette {
            val material = NativeSurfaceMaterial
            fun role(id: Int) = material.color(context, dark, id)
            return NativeReaderPalette(
                role(material.PAGE_FILL), role(material.PAGE_INK), role(material.NEUTRAL_INK),
                role(material.MUTED_INK), role(material.OUTLINE_VARIANT), role(material.FILLED_FILL),
                role(material.TERTIARY), material.pageGrainAlpha(dark),
            )
        }
    }
}
