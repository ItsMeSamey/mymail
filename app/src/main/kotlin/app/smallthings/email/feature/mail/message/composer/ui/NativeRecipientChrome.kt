package app.smallthings.email.legacy.ui.compose

import android.content.Context
import android.text.TextPaint
import android.text.style.CharacterStyle
import android.text.style.UpdateAppearance
import android.util.TypedValue
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import org.smallthingz.ui.NativeSurfaceMaterial
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette
import app.smallthings.email.android.R as NativeThemeR
import android.graphics.Canvas
import android.graphics.Path
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.graphics.drawable.DrawableWrapper
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import org.smallthingz.ui.NativeWindowBackdrop
import kotlin.math.roundToInt

/** Shared paint cache for retained rows and off-hierarchy token snapshots; never owns editor state. */
internal class RecipientChromePalette(private val context: Context) {
    var dark = context.nativeThemeIsDark()
        private set
    private val surfaceValue = TypedValue()
    private var configuration = context.resources.configuration.hashCode()
    private var themeSurface = currentSurface()
    var colors = context.nativeSemanticPalette(dark)
        private set
    var accent: Int = matchInk()
        private set

    private fun matchInk(): Int {
        val grain = NativeSurfaceMaterial.foregroundGrainAlpha(dark)
        fun resolve(fill: Int, ink: Int) = NativeSurfaceMaterial.pageInk(fill, grain, ink).toInt()
        val ink = resolve(colors.surfaceContainerHighest, colors.primary)
        if (resolve(colors.surfaceContainerHigh, ink) == ink) return ink
        return resolve(colors.surfaceContainerHighest, colors.onSurface)
    }

    // A popup may open after a theme change. Each window needs its own mutable drawable.
    fun popupBackground(): Drawable {
        refresh()
        return surface(colors.surfaceContainerHigh, colors.outlineVariant, 12, 4)
    }

    fun surface(fill: Int, stroke: Int, radiusDp: Int, paddingDp: Int = 0): Drawable {
        val density = context.resources.displayMetrics.density
        val radius = radiusDp * density
        val clipped = object : DrawableWrapper(NativeWindowBackdrop.foreground(fill, dark)) {
            private val path = Path()
            override fun onBoundsChange(bounds: Rect) {
                super.onBoundsChange(bounds)
                path.rewind()
                path.addRoundRect(bounds.left.toFloat(), bounds.top.toFloat(), bounds.right.toFloat(),
                    bounds.bottom.toFloat(), radius, radius, Path.Direction.CW)
            }
            override fun draw(canvas: Canvas) {
                val save = canvas.save()
                try {
                    canvas.clipPath(path)
                    super.draw(canvas)
                } finally {
                    canvas.restoreToCount(save)
                }
            }
        }
        val edge = GradientDrawable().apply {
            setColor(android.graphics.Color.TRANSPARENT)
            cornerRadius = radius
            setStroke(density.roundToInt().coerceAtLeast(1), stroke)
        }
        val padding = (paddingDp * density).roundToInt()
        return LayerDrawable(arrayOf(clipped, edge)).apply { setPadding(padding, padding, padding, padding) }
    }

    private fun currentSurface(): Int {
        val resolved = context.theme.resolveAttribute(NativeThemeR.attr.colorSurface, surfaceValue, true)
        return if (resolved &&
            surfaceValue.type in TypedValue.TYPE_FIRST_COLOR_INT..TypedValue.TYPE_LAST_COLOR_INT) {
            surfaceValue.data
        } else NativeSurfaceMaterial.pageColor(context, context.nativeThemeIsDark())
    }

    /** A token does not receive hierarchy configuration callbacks; sample only paint identity at draw time. */
    fun refresh(): Boolean {
        val currentConfiguration = context.resources.configuration.hashCode()
        val currentSurface = currentSurface()
        if (configuration == currentConfiguration && themeSurface == currentSurface) return false
        configuration = currentConfiguration
        themeSurface = currentSurface
        dark = context.nativeThemeIsDark()
        colors = context.nativeSemanticPalette(dark)
        accent = matchInk()
        return true
    }
}

/** Matching boundaries remain owned by RecipientAdapter; only the match ink follows the native palette. */
internal class NativeRecipientHighlightSpan(private val chrome: RecipientChromePalette) : CharacterStyle(), UpdateAppearance {
    override fun updateDrawState(textPaint: TextPaint) {
        textPaint.color = chrome.accent
    }
}
