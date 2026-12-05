@file:JvmName("NativeSemanticColorsKt")
@file:JvmMultifileClass

package app.smallthings.email.core.ui.theme.api

import android.content.Context
import android.util.TypedValue
import androidx.appcompat.R as AppCompatR
import kotlin.math.min
import androidx.core.graphics.ColorUtils

/** Semantic foreground and container tones for a Mail swipe action. */
data class NativeColorRoles(
    val accent: Int,
    val onAccent: Int,
    val accentContainer: Int,
    val onAccentContainer: Int,
)

/** AndroidX Core supplies the Material hue, chroma, and tone conversion for the swipe palette. */
fun nativeColorRoles(color: Int, isLight: Boolean): NativeColorRoles {
    val source = FloatArray(3).also { ColorUtils.colorToM3HCT(color, it) }
    fun tone(value: Float) = ColorUtils.M3HCTToColor(source[0], source[1], value)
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
    val source = FloatArray(3).also { ColorUtils.colorToM3HCT(color, it) }
    val target = FloatArray(3).also { ColorUtils.colorToM3HCT(towards, it) }
    val clockwise = normalizedHue(target[0] - source[0])
    val distance = min(clockwise, 360f - clockwise)
    val direction = if (clockwise <= 180f) 1f else -1f
    val hue = normalizedHue(source[0] + min(distance * 0.5f, 15f) * direction)
    return ColorUtils.M3HCTToColor(hue, source[1], source[2])
}

fun nativeHarmonizeWithPrimary(context: Context, color: Int): Int =
    nativeHarmonize(color, context.nativeSemanticPalette().primary)

private fun normalizedHue(value: Float): Float = ((value % 360f) + 360f) % 360f
