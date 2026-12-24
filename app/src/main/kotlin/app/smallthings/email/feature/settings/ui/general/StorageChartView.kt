package app.smallthings.email.legacy.ui.settings.general

import android.content.Context
import android.graphics.Canvas
import android.widget.FrameLayout
import smallthingz.ui.components.NativeColorScheme
import smallthingz.ui.email.EmailStorageChart
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Track the frame actually drawn by the shared chart so a queued rebind cannot redirect a tap. */
internal class StorageChartView(context: Context) : FrameLayout(context) {
    data class Geometry(val cx: Float = 0f, val cy: Float = 0f, val diameter: Float = 0f)

    class Frame(
        val revision: Long,
        val geometry: Geometry,
        val slices: List<Long>,
        val scheme: NativeColorScheme,
        val colors: List<Int>,
    ) {
        val cx = geometry.cx
        val cy = geometry.cy
        val outer = geometry.diameter / 2
        val inner = outer - geometry.diameter * .19f

        fun marker(slot: Int) = if ((slices.getOrNull(slot) ?: 0) > 0) colors[slot] else 0

        fun hit(x: Float, y: Float): StorageCategory? {
            val radius = hypot(x - cx, y - cy)
            if (radius !in inner..outer || slices.isEmpty()) return null
            val angle = ((Math.toDegrees(atan2((y - cy).toDouble(), (x - cx).toDouble())) + 450) % 360).toFloat()
            val total = slices.sumOf { it.toDouble() }
            var cumulative = 0.0
            for ((slot, bytes) in slices.withIndex()) {
                cumulative += bytes
                if (angle < (360.0 * (cumulative / total)).toFloat()) return visibleStorageCategories.getOrNull(slot)
            }
            return null
        }
    }

    private val chart = EmailStorageChart(context)
    private var frame: Frame? = null
    var drawnFrame: Frame? = null
        private set

    init {
        addView(chart, LayoutParams(-1, -2))
    }

    fun geometry(): Geometry {
        val w = (width - paddingLeft - paddingRight).coerceAtLeast(0)
        val h = (height - paddingTop - paddingBottom).coerceAtLeast(0)
        val diameter = minOf(w, h, (128 * resources.displayMetrics.density).roundToInt())
        return Geometry(paddingLeft + w / 2f, paddingTop + h / 2f, diameter.toFloat())
    }

    fun bindFrame(value: Frame?) {
        if (frame === value) return
        frame = value
        if (value == null) drawnFrame = null else chart.bind(value.slices, value.scheme, value.colors)
        invalidate()
    }

    override fun onDetachedFromWindow() {
        drawnFrame = null
        super.onDetachedFromWindow()
    }

    override fun dispatchDraw(canvas: Canvas) {
        drawnFrame = null
        val current = frame ?: return
        super.dispatchDraw(canvas)
        if (current.outer > 0 && current.geometry == geometry()) drawnFrame = current
    }
}
