package app.smallthings.email.legacy.ui.settings.general

import android.content.Context
import androidx.core.graphics.ColorUtils
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import smallthingz.ui.components.NativeUiAppearance
import kotlin.math.roundToInt

/** The chart and accessible legend share one classification and palette for this fragment view. */
internal class StorageOverviewPresentation : AutoCloseable {
    var reading: StorageOverview? = null
        private set
    var calculating = true
        private set
    var refreshFailed = false
        private set
    var frame: StorageChartView.Frame? = null
        private set
    private var limits = emptyMap<StorageCategory, Int?>()
    private var closed = false
    private var revision = 0L
    private var geometry = StorageChartView.Geometry()
    var side = 0
        private set
    var gap = 0
        private set
    var markerDiameter = 0
        private set

    fun update(reading: StorageOverview?, calculating: Boolean, refreshFailed: Boolean, limitFor: (StorageCategory) -> Int?) {
        this.reading = reading
        this.calculating = calculating
        this.refreshFailed = refreshFailed
        limits = visibleStorageCategories.associateWith(limitFor)
    }

    fun limit(category: StorageCategory) = limits[category]?.takeIf {
        it != 0 || category == StorageCategory.REMOTE_IMAGES || category == StorageCategory.RENDERED_MESSAGES
    }

    fun geometry(chart: StorageChartView) {
        geometry = chart.geometry()
    }

    fun sync(context: Context): Boolean {
        if (closed) return false
        val density = context.resources.displayMetrics.density
        side = (16 * density).toInt()
        gap = (8 * density).roundToInt()
        markerDiameter = (14 * density).roundToInt()
        val scheme = NativeUiAppearance.Default.resolveColorScheme(context, context.nativeThemeIsDark())
        val palette = if (ColorUtils.calculateLuminance(scheme.background) > 0.5) light else dark
        val slices = reading?.categorySlices().orEmpty()
        val old = frame
        val changed = old == null || old.geometry != geometry || old.slices != slices
        if (changed) revision++
        if (changed || old?.scheme != scheme) {
            frame = StorageChartView.Frame(revision, geometry, slices, scheme, palette.take(slices.size))
        }
        return true
    }

    fun select(slot: Int): StorageCategory? = frame?.let { visibleStorageCategories.getOrNull(slot) }

    override fun close() {
        closed = true
        frame = null
    }

    private companion object {
        val light = listOf(0xff285bb1, 0xffb15d00, 0xff008374, 0xffac426b, 0xff8845a0, 0xff617600, 0xff9b372c, 0xff657480)
            .map(Long::toInt)
        val dark = listOf(0xff72acff, 0xfff6ad55, 0xff48ceb4, 0xffff91b9, 0xffb69dfc, 0xffc2d96d, 0xfff3836d, 0xff99a7b4)
            .map(Long::toInt)
    }
}

/** Subtract each share so an overflowing sum cannot pass as a complete reading. */
internal fun StorageOverview.categorySlices(): List<Long>? {
    if (!breakdownMatchesTotal || totalBytes == null || totalBytes <= 0) return null
    var remaining: Long = totalBytes
    val slices = visibleStorageCategories.map { category ->
        val bytes = categories[category] ?: return null
        if (bytes < 0 || bytes > remaining) return null
        remaining -= bytes
        bytes
    }
    if (remaining != (unattributedBytes ?: 0L)) return null
    return if (remaining > 0) slices + remaining else slices
}
