package app.smallthings.email.legacy.ui.settings.general

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.view.ViewGroup
import androidx.core.graphics.ColorUtils
import androidx.core.view.descendants
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import app.smallthings.email.android.R
import app.smallthings.email.legacy.ui.settings.SettingsRowAppearance
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeColorScheme
import smallthingz.ui.components.NativeSettingsRow
import smallthingz.ui.mail.MailStorageChart
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToInt

class StorageUsagePreference(context: Context, attrs: AttributeSet) : Preference(context, attrs) {
    internal var openCategory: ((StorageCategory) -> Unit)? = null
    internal var usage: StorageOverview? = null
        set(value) {
            if (field == value) return
            field = value
            notifyChanged()
        }

    init {
        layoutResource = R.layout.preference_reverb
        isPersistent = false
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        holder.isDividerAllowedAbove = false
        holder.isDividerAllowedBelow = false
        holder.itemView.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        val container = holder.findViewById(R.id.reverb_preference_content) as FrameLayout
        val content = container.getChildAt(0) as? StorageUsageContent ?: StorageUsageContent(container.context).also {
            container.removeAllViews()
            container.addView(it, FrameLayout.LayoutParams(-1, -2))
        }
        content.openCategory = { openCategory?.invoke(it) }
        content.bind(usage)
    }
}

private class StorageUsageContent(context: Context) : FrameLayout(context) {
    private val appearance = SettingsRowAppearance(context)
    private val surface get() = appearance.ui.appearance.groupSurfaces.settingsGroup
    private val group = surface.create(context)
    private val chart = MailStorageChart(context)
    private val total = NativeSettingsRow(context, appearance.ui.colors.settingsControls)
    private var usage: StorageOverview? = null
    var openCategory: ((StorageCategory) -> Unit)? = null
    private val taps = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        private var pressed: StorageCategory? = null
        override fun onDown(e: MotionEvent): Boolean {
            pressed = hit(e)
            return pressed != null
        }
        override fun onSingleTapUp(e: MotionEvent): Boolean {
            val released = hit(e)
            if (released != null && released == pressed) openCategory?.invoke(released)
            pressed = null
            return released != null
        }
    }).apply {
        // Successive taps are independent, including after a tap in the hole.
        setOnDoubleTapListener(null)
    }

    private fun hit(event: MotionEvent): StorageCategory? {
        val slices = usage?.categorySlices() ?: return null
        val width = chart.width - chart.paddingLeft - chart.paddingRight
        val height = chart.height - chart.paddingTop - chart.paddingBottom
        val dx = event.x - chart.paddingLeft - width / 2.0
        val dy = event.y - chart.paddingTop - height / 2.0
        // EmailStorageChart measures a 128dp-high content box; its stroke occupies 19% of the diameter.
        // This view uses its normal wrap-content height, so narrowing the width also shrinks the ring.
        val diameter = minOf(width, height, (128 * chart.resources.displayMetrics.density).roundToInt())
        val radius = hypot(dx, dy)
        if (diameter <= 0 || radius < diameter * 0.31 || radius > diameter * 0.5) return null
        val degrees = (Math.toDegrees(atan2(dy, dx)) + 450.0) % 360.0
        val offset = degrees / 360.0 * slices.sum().toDouble()
        var end = 0L
        for ((index, bytes) in slices.withIndex()) {
            end += bytes
            if (bytes > 0 && offset < end) return visibleStorageCategories.getOrNull(index)
        }
        return null
    }

    init {
        addView(group, LayoutParams(-1, -2))
        group.addRow(total, NativeGroupLayout.LayoutParams(-1, -2))
        // Each slice has an equivalent focusable legend row with its name, value and action.
        chart.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        chart.filterTouchesWhenObscured = true
        chart.setOnTouchListener { _, event -> taps.onTouchEvent(event) }
        group.addRow(chart, NativeGroupLayout.LayoutParams(-1, -2))
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        bind(usage)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        bind(usage)
    }

    fun bind(value: StorageOverview?) {
        usage = value
        appearance.refresh(checkColors = true)
        val ui = appearance.ui
        surface.bind(group, ui.colors)
        val layout = ui.appearance.settingsSelectors.retentionSection
        val side = (layout.sideInsetDp * ui.textDensity.density).toInt()
        val gap = (layout.stackedGapDp * ui.textDensity.density).roundToInt()
        setPaddingRelative(side, gap, side, gap)
        chart.setPadding(0, gap, 0, gap)
        val data = value?.dataBytes
        val cache = value?.cacheBytes
        val slices = value?.categorySlices()
        val buckets = if (data != null && cache != null && cache in 0..data) listOf(data - cache, cache) else null
        chart.visibility = if (value?.totalBytes == null) View.GONE else View.VISIBLE
        if (slices != null) {
            chart.bind(slices, ui.colors, storageSliceColors(ui.colors).take(slices.size))
        } else {
            chart.bind(buckets ?: listOfNotNull(value?.totalBytes), ui.colors)
        }
        val breakdown = buckets?.let {
            resources.getString(R.string.storage_android_data_breakdown, context.storageSize(it[0]), context.storageSize(it[1]))
        }
        val size = if (value == null) resources.getString(R.string.email_storage_calculating) else context.storageSize(value.totalBytes)
        total.applyPalette(ui.colors.settingsControls)
        val note = when {
            value?.estimated == true -> resources.getString(R.string.storage_android_unavailable)
            value?.breakdownMatchesTotal == false -> resources.getString(R.string.storage_partial_breakdown)
            else -> null
        }
        val otherVolumes = value?.otherVolumesBytes?.takeIf { it > 0 }?.let {
            resources.getString(R.string.storage_other_volumes_size, context.storageSize(it))
        }
        total.bind(size, detail = listOfNotNull(breakdown, otherVolumes, note).joinToString("\n"))
        total.titleView.contentDescription = size.takeIf { value?.totalBytes != null && !value.estimated }?.let {
            resources.getString(R.string.storage_total_a11y, it)
        }
    }
}

/** The generic preference icon adopts the row's ink. A category marker keeps its chart color. */
class StorageCategoryPreference(context: Context, attrs: AttributeSet) : ReverbActionPreference(context, attrs) {
    internal var markerIndex: Int? = null
        set(value) {
            if (field == value) return
            field = value
            notifyChanged()
        }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        val row = (holder.itemView as ViewGroup).descendants.filterIsInstance<NativeSettingsRow>().firstOrNull() ?: return
        val index = markerIndex
        var dot = row.findViewWithTag<View>(MARKER_TAG)
        if (index == null) {
            dot?.visibility = View.GONE
            return
        }
        if (dot == null) {
            dot = View(context).apply {
                tag = MARKER_TAG
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL }
            }
            val size = (8 * context.resources.displayMetrics.density).toInt()
            row.setAccessory(dot, FrameLayout.LayoutParams(size, size))
        }
        dot.visibility = View.VISIBLE
        (dot.background as GradientDrawable).setColor(
            storageSliceColors(context.reverbUiEnvironment().colors)[index])
    }

    private companion object {
        const val MARKER_TAG = "storageCategoryMarker"
    }
}

/** One paint per category and one for the optional unassigned slice. */
internal fun storageSliceColors(colors: NativeColorScheme): List<Int> {
    val background = ColorUtils.setAlphaComponent(colors.raised, 255)
    val themePaints = listOf(colors.primary, colors.tertiary, colors.secondary, colors.outline,
        colors.error, colors.onPrimaryContainer, colors.onTertiaryContainer, colors.onSurface)
    val ink = ColorUtils.setAlphaComponent(colors.onSurface, 255)
    val neutralInk = when {
        ColorUtils.calculateContrast(ink, background) >= 7.0 -> ink
        ColorUtils.calculateContrast(Color.BLACK, background) > ColorUtils.calculateContrast(Color.WHITE, background) -> Color.BLACK
        else -> Color.WHITE
    }
    val shades = List(32) { ColorUtils.blendARGB(background, neutralInk, (32 - it) / 32f) }
    return buildList {
        for (paint in themePaints) {
            val color = ColorUtils.setAlphaComponent(paint, 255)
            val distinct = color !in this && ColorUtils.calculateContrast(color, background) >= 3.0
            add(if (distinct) color else shades.first { it !in this && ColorUtils.calculateContrast(it, background) >= 3.0 })
        }
    }
}
