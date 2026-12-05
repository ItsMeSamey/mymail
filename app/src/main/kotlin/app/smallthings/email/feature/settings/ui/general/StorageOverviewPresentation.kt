package app.smallthings.email.legacy.ui.settings.general

import androidx.core.graphics.ColorUtils
import android.content.Context
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette
import org.smallthingz.ui.NativeSurfaceMaterial
import org.smallthingz.ui.NativeStorageOverview

/** Shared by this fragment view's accessible rows and chart. */
internal class StorageOverviewPresentation : AutoCloseable {
    val scene = NativeStorageOverview()
    private val amounts = LongArray(14) { -1L }
    val limits = IntArray(7)
    private var knownLimits = 0
    private var flags = NativeStorageOverview.CALCULATING
    private var value: StorageOverview? = null
    private var dirty = true
    private var closed = false
    private var lastBackground = 0
    private var lastOutline = 0
    private var lastGrain = -1
    private var density = 0f
    private var left = 0
    private var top = 0
    private var width = 0
    private var height = 0
    var frame: StorageChartView.Frame? = null
        private set

    fun update(reading: StorageOverview?, calculating: Boolean, refreshFailed: Boolean, limitFor: (StorageCategory) -> Int?) {
        var presentLimits = 0
        visibleStorageCategories.forEachIndexed { i, category ->
            val limit = limitFor(category)
            if (limit != null) presentLimits = presentLimits or (1 shl i)
            if (limits[i] != (limit ?: 0)) dirty = true
            limits[i] = limit ?: 0
        }
        val state = (if (reading != null) NativeStorageOverview.HAS_OVERVIEW else 0) or
            (if (reading?.estimated == true) NativeStorageOverview.ESTIMATED else 0) or
            (if (reading?.breakdownMatchesTotal == true) NativeStorageOverview.MATCHES else 0) or
            (if (calculating) NativeStorageOverview.CALCULATING else 0) or
            (if (refreshFailed) NativeStorageOverview.REFRESH_FAILED else 0)
        if (flags != state || knownLimits != presentLimits || reading != value) {
            dirty = true
            flags = state
            knownLimits = presentLimits
            value = reading
            visibleStorageCategories.forEachIndexed { i, category -> amounts[i] = reading?.categories?.get(category) ?: -1 }
            amounts[7] = reading?.unattributedBytes ?: -1
            amounts[8] = reading?.totalBytes ?: -1
            amounts[9] = reading?.nonCacheDataBytes ?: -1
            amounts[10] = reading?.cacheBytes?.takeIf { amounts[9] >= 0 } ?: -1
            amounts[11] = reading?.otherVolumesBytes ?: -1
            amounts[13] = reading?.installVolumeTotalBytes ?: -1
            amounts[12] = reading?.installVolume?.code?.takeIf { amounts[13] >= 0 } ?: -1
        }
    }

    fun geometry(chart: StorageChartView) {
        val x = chart.paddingLeft
        val y = chart.paddingTop
        val w = (chart.width - x - chart.paddingRight).coerceAtLeast(0)
        val h = (chart.height - y - chart.paddingBottom).coerceAtLeast(0)
        if (x != left || y != top || w != width || h != height) {
            left = x; top = y; width = w; height = h
            dirty = true
        }
    }

    fun sync(context: Context): Boolean {
        if (closed) return false
        val dark = context.nativeThemeIsDark()
        val palette = context.nativeSemanticPalette(dark)
        val scale = context.resources.displayMetrics.density
        val grainAlpha = NativeSurfaceMaterial.foregroundGrainAlpha(dark)
        if (!dirty && lastBackground == palette.background && lastOutline == palette.outline &&
            lastGrain == grainAlpha && density == scale) return true
        val count = scene.bind(1, amounts, flags, limits, knownLimits, left, top, width, height, scale,
            ColorUtils.calculateLuminance(palette.background) > 0.5, palette.outline, grainAlpha, 16f, 8f)
        if (count < 0) {
            close()
            return false
        }
        val strokes = ArrayList<StorageChartView.Stroke>(count)
        var grain = 0
        for (index in 0 until count) {
            val offset = 5 * index
            val ink = scene.words[offset + 2]
            when (scene.words[offset]) {
                NativeStorageOverview.OVAL -> strokes += StorageChartView.Stroke(ink, null, null)
                NativeStorageOverview.ARC -> strokes += StorageChartView.Stroke(ink,
                    Float.fromBits(scene.words[offset + 3]), Float.fromBits(scene.words[offset + 4]))
                NativeStorageOverview.GRAIN -> grain = ink
            }
        }
        val ring = scene.annulus
        frame = StorageChartView.Frame(ring[0], ring[1], ring[2], ring[3], strokes, grain)
        dirty = false
        density = scale
        lastBackground = palette.background
        lastOutline = palette.outline
        lastGrain = grainAlpha
        return true
    }

    fun rowBytes(slot: Int): Long? = amounts[slot].takeIf { it >= 0 }
    fun select(slot: Int): StorageCategory? =
        visibleStorageCategories.getOrNull(scene.event(NativeStorageOverview.LEGEND, slot.toLong(), 0f, 0f))

    override fun close() {
        closed = true
        frame = null
        scene.close()
    }
}
