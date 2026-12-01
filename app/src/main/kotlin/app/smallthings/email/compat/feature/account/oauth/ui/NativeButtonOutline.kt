package app.smallthings.email.compat.feature.account.oauth.ui

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import smallthingz.ui.components.NativeMaterialButtonView
import kotlin.math.min

/** Draws the source outline over the retained native button surface without replacing its input/ripple handling. */
internal fun NativeMaterialButtonView.applyNativeOutline(color: Int) {
    val button = this
    val density = resources.displayMetrics.density
    val sourceAlpha = color ushr 24
    foreground = object : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.STROKE
            strokeWidth = density
        }
        private var opacity = 255

        override fun draw(canvas: Canvas) {
            val surface = button.getChildAt(0) ?: return
            val inset = paint.strokeWidth / 2f
            val radius = (min(20f * density, min(surface.width, surface.height) / 2f) - inset).coerceAtLeast(0f)
            paint.alpha = sourceAlpha * (if (button.isEnabled) opacity else opacity * 38 / 100) / 255
            canvas.drawRoundRect(
                surface.left + inset, surface.top + inset,
                surface.right - inset, surface.bottom - inset,
                radius, radius, paint,
            )
        }

        override fun setAlpha(alpha: Int) { opacity = alpha; invalidateSelf() }
        override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter; invalidateSelf() }
        @Deprecated("Deprecated in Android")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }
}
