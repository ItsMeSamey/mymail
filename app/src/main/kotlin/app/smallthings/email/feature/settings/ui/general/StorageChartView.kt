package app.smallthings.email.legacy.ui.settings.general

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import org.smallthingz.ui.NativeSemanticPalette
import org.smallthingz.ui.NativeSurfaceMaterial
import kotlin.math.roundToInt

/** Paints the commands and hit geometry projected by the storage overview. */
internal class StorageChartView(context: Context) : View(context) {
    data class Stroke(val color: Int, val start: Float?, val sweep: Float?)
    data class Frame(val cx: Float, val cy: Float, val outer: Float, val inner: Float,
        val strokes: List<Stroke>, val grainAlpha: Int)

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val grain = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val bounds = RectF()
    private val preferredDiameter get() = (128 * resources.displayMetrics.density).roundToInt()
    private var frame: Frame? = null
    private var fallback: List<Stroke> = emptyList()

    fun bindFrame(value: Frame) {
        frame = value
        invalidate()
    }

    fun bind(bytes: List<Long>, palette: NativeSemanticPalette) {
        frame = null
        val inks = storageSliceColors(palette.background)
        val total = bytes.sumOf { it.toDouble() }
        var cumulative = 0.0
        var start = 0f
        fallback = if (total <= 0.0) listOf(Stroke(palette.outline, null, null)) else
            bytes.mapIndexedNotNull { i, amount ->
                if (amount <= 0) return@mapIndexedNotNull null
                cumulative += amount
                val end = (360.0 * cumulative / total).toFloat()
                Stroke(inks[i], start - 90f, end - start).also { start = end }
            }
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(resolveSize(preferredDiameter + paddingLeft + paddingRight, widthMeasureSpec),
            resolveSize(preferredDiameter + paddingTop + paddingBottom, heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        val current = frame
        val w = width - paddingLeft - paddingRight
        val h = height - paddingTop - paddingBottom
        val outer = current?.outer ?: (minOf(w, h, preferredDiameter) / 2f)
        val inner = current?.inner ?: (outer * .62f)
        if (outer <= inner) return
        val x = current?.cx ?: (paddingLeft + w / 2f)
        val y = current?.cy ?: (paddingTop + h / 2f)
        val radius = (outer + inner) / 2f
        bounds.set(x - radius, y - radius, x + radius, y + radius)
        paint.strokeWidth = outer - inner
        for (stroke in current?.strokes ?: fallback) {
            paint.color = stroke.color
            if (stroke.start == null || stroke.sweep == null) canvas.drawOval(bounds, paint)
            else canvas.drawArc(bounds, stroke.start, stroke.sweep, false, paint)
        }
        val alpha = current?.grainAlpha ?: NativeSurfaceMaterial.foregroundGrainAlpha(context.nativeThemeIsDark())
        if (alpha > 0) {
            grain.shader = NativeSurfaceMaterial.grainShader()
            grain.strokeWidth = paint.strokeWidth
            grain.alpha = alpha
            canvas.drawOval(bounds, grain)
        }
    }
}
