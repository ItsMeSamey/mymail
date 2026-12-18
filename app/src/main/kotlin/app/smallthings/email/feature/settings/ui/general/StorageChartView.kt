package app.smallthings.email.legacy.ui.settings.general

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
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
    fun bindFrame(value: Frame?) {
        if (frame === value) return
        frame = value
        if (value == null) drawnFrame = null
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
        val current = frame ?: return
        if (current.outer <= current.inner) return
        val radius = (current.outer + current.inner) / 2f
        bounds.set(current.cx - radius, current.cy - radius, current.cx + radius, current.cy + radius)
        paint.strokeWidth = current.outer - current.inner
        val alpha = drawCommands(canvas, current.commands)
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
