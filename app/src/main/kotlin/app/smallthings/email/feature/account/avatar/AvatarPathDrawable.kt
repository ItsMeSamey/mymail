package app.smallthings.email.feature.account.avatar

import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.Rect
import android.graphics.drawable.Drawable
import kotlin.math.roundToInt

/** Draws a stored avatar path in its 24-unit square viewport. */
internal class AvatarPathDrawable(private val path: Path, density: Float) : Drawable() {
    private val size = (24f * density).roundToInt()
    private val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val paint = Paint(Paint.DITHER_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val destination = Rect()
    private var mask: Bitmap? = null
    private var tint: ColorStateList? = ColorStateList.valueOf(Color.WHITE)
    private var tintColor: Int? = Color.WHITE
    private var tintFilter: ColorFilter? = PorterDuffColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN)
    private var colorFilterOverride: ColorFilter? = null

    override fun onBoundsChange(bounds: Rect) {
        val side = minOf(bounds.width(), bounds.height())
        val left = bounds.left + ((bounds.width() - side) / 2f).roundToInt()
        val top = bounds.top + ((bounds.height() - side) / 2f).roundToInt()
        destination.set(left, top, left + side, top + side)
    }

    override fun draw(canvas: Canvas) {
        val side = destination.width()
        if (side <= 0 || paint.alpha == 0) return
        // Cache coverage independently of tint so a themed rebind never redraws the path.
        val coverage = mask?.takeIf { it.width == side } ?: Bitmap.createBitmap(side, side, Bitmap.Config.ALPHA_8).also {
            Canvas(it).apply {
                scale(side / 24f, side / 24f)
                drawPath(path, maskPaint)
            }
            it.prepareToDraw()
            mask = it
        }
        paint.colorFilter = colorFilterOverride ?: tintFilter
        canvas.drawBitmap(coverage, null, destination, paint)
    }

    override fun getIntrinsicWidth(): Int = size
    override fun getIntrinsicHeight(): Int = size

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
        invalidateSelf()
    }

    override fun getAlpha(): Int = paint.alpha

    override fun setColorFilter(colorFilter: ColorFilter?) {
        colorFilterOverride = colorFilter
        invalidateSelf()
    }

    override fun getColorFilter(): ColorFilter? = colorFilterOverride

    override fun setTintList(tint: ColorStateList?) {
        this.tint = tint
        onStateChange(state)
    }

    override fun isStateful(): Boolean = tint?.isStateful == true

    override fun onStateChange(state: IntArray): Boolean {
        val color = tint?.let { it.getColorForState(state, it.defaultColor) }
        if (color == tintColor) return false
        tintColor = color
        tintFilter = color?.let { PorterDuffColorFilter(it, PorterDuff.Mode.SRC_IN) }
        invalidateSelf()
        return true
    }

    @Deprecated("Deprecated by Android")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
