package app.smallthings.email.legacy.ui.settings.general

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import org.smallthingz.ui.NativeSemanticPalette
import org.smallthingz.ui.NativeStorageOverview
import org.smallthingz.ui.NativeSurfaceMaterial
import kotlin.math.roundToInt

/** Paints the commands and hit geometry projected by the storage overview. */
internal class StorageChartView(context: Context) : View(context) {
    /** The scene reuses its output arrays while this view may still be displaying a previous bind. */
    class Frame(scene: NativeStorageOverview, count: Int) {
        val revision = scene.revision
        val cx = scene.annulus[0]
        val cy = scene.annulus[1]
        val outer = scene.annulus[2]
        val inner = scene.annulus[3]
        val commands = scene.words.copyOf(count * WORDS_PER_COMMAND)

        companion object {
            const val WORDS_PER_COMMAND = 5
        }
    }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val grain = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val bounds = RectF()
    private val preferredDiameter get() = (128 * resources.displayMetrics.density).roundToInt()
    private var frame: Frame? = null
    var drawnFrame: Frame? = null
        private set
    private var fallback = IntArray(0)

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
        fallback = if (total <= 0.0) {
            intArrayOf(NativeStorageOverview.OVAL, 0, palette.outline, 0, 0)
        } else {
            val words = IntArray(bytes.count { it > 0 } * Frame.WORDS_PER_COMMAND)
            var offset = 0
            bytes.forEachIndexed { i, amount ->
                if (amount <= 0) return@forEachIndexed
                cumulative += amount
                val end = (360.0 * cumulative / total).toFloat()
                words[offset] = NativeStorageOverview.ARC
                words[offset + 2] = inks[i]
                words[offset + 3] = (start - 90f).toBits()
                words[offset + 4] = (end - start).toBits()
                offset += Frame.WORDS_PER_COMMAND
                start = end
            }
            words
        }
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(resolveSize(preferredDiameter + paddingLeft + paddingRight, widthMeasureSpec),
            resolveSize(preferredDiameter + paddingTop + paddingBottom, heightMeasureSpec))
    }

    override fun onDetachedFromWindow() {
        drawnFrame = null
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        drawnFrame = null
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
        val frameGrain = drawCommands(canvas, current?.commands ?: fallback)
        val alpha = if (current == null) NativeSurfaceMaterial.foregroundGrainAlpha(context.nativeThemeIsDark()) else frameGrain
        if (alpha > 0) {
            grain.shader = NativeSurfaceMaterial.grainShader()
            grain.strokeWidth = paint.strokeWidth
            grain.alpha = alpha
            canvas.drawOval(bounds, grain)
        }
        drawnFrame = current
    }

    private fun drawCommands(canvas: Canvas, words: IntArray): Int {
        var grainAlpha = 0
        for (offset in words.indices step Frame.WORDS_PER_COMMAND) {
            val ink = words[offset + 2]
            when (words[offset]) {
                NativeStorageOverview.OVAL -> {
                    paint.color = ink
                    canvas.drawOval(bounds, paint)
                }
                NativeStorageOverview.ARC -> {
                    paint.color = ink
                    canvas.drawArc(bounds, Float.fromBits(words[offset + 3]), Float.fromBits(words[offset + 4]), false, paint)
                }
                NativeStorageOverview.GRAIN -> grainAlpha = ink
            }
        }
        return grainAlpha
    }
}
