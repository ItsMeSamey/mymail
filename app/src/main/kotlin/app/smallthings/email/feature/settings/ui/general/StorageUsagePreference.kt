package app.smallthings.email.legacy.ui.settings.general

import android.content.Context
import android.content.res.Configuration
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.view.ViewGroup
import androidx.core.graphics.ColorUtils
import androidx.core.view.descendants
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import app.smallthings.email.android.R
import app.smallthings.email.legacy.ui.settings.SettingsRowAppearance
import smallthingz.ui.components.NativeColorScheme
import smallthingz.ui.components.NativeText
import smallthingz.ui.components.NativeTextStyle
import smallthingz.ui.components.NativeTextRole
import smallthingz.ui.components.NativeSettingsRow
import smallthingz.ui.mail.MailStorageChart
import org.smallthingz.ui.NativeStorageOverview
import smallthingz.ui.email.EmailStorageChart
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToInt

class StorageUsagePreference(context: Context, attrs: AttributeSet) : Preference(context, attrs) {
    internal var presentation: StorageOverviewPresentation? = null
    internal var refreshPresentation: (() -> Unit)? = null
    internal var openCategory: ((StorageCategory) -> Unit)? = null
    internal var usage: StorageOverview? = null
        set(value) {
            if (field == value) return
            field = value
            refreshPresentation?.invoke()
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
        content.bind(this)
    }
}

private class StorageUsageContent(context: Context) : LinearLayout(context) {
    private val appearance = SettingsRowAppearance(context)
    private val chart = MailStorageChart(context)
    private val total = object : NativeSettingsRow(context, appearance.ui.colors.settingsControls) {
        // The detached label uses the same native shaping and line-height rules as the shown detail.
        private val statusMeasure = NativeText(context, appearance.ui.colors.settingsControls,
            style.detailTextStyle ?: NativeTextStyle(style.detailSizeSp), NativeTextRole.MUTED)
        var detailWithStatus = ""
        private var measuredFor: String? = null
        private var measuredWidthForStatus = 0

        override fun onConfigurationChanged(newConfig: Configuration) {
            measuredFor = null
            statusMeasure.dispatchConfigurationChanged(newConfig)
            super.onConfigurationChanged(newConfig)
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val available = (MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight).coerceAtLeast(1)
            if (measuredFor != detailWithStatus || measuredWidthForStatus != available) {
                measuredFor = detailWithStatus
                measuredWidthForStatus = available
                // Shape the possible status at the real width. Only the current detail
                // is displayed and published to accessibility.
                detailView.minHeight = if (detailWithStatus.isEmpty()) 0 else {
                    statusMeasure.layoutDirection = layoutDirection
                    statusMeasure.textDirection = detailView.textDirection
                    statusMeasure.setPadding(detailView.paddingLeft, detailView.paddingTop,
                        detailView.paddingRight, detailView.paddingBottom)
                    statusMeasure.text = detailWithStatus
                    statusMeasure.measure(MeasureSpec.makeMeasureSpec(available, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
                    statusMeasure.measuredHeight
                }
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }
    private var owner: StorageUsagePreference? = null
    private var slices: List<Long>? = null
    private var chartRevision = 0L
    private var nativePress: StorageOverviewPresentation? = null
    private var nativeRevision = 0L
    private var paintedFrame: EmailStorageChart.Frame? = null
    private fun cancelNative() {
        nativePress?.scene?.event(NativeStorageOverview.CANCEL, 0L, 0f, 0f, nativeRevision)
        nativePress = null
    }
    private val taps = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        private var pressed: StorageCategory? = null
        private var pressedRevision = 0L
        override fun onDown(e: MotionEvent): Boolean {
            cancelNative()
            val model = owner?.presentation
            if (model?.frame != null) {
                pressed = null
                nativeRevision = model.scene.revision
                val accepted = model.scene.event(NativeStorageOverview.DOWN, e.getPointerId(0).toLong(),
                    e.x, e.y, nativeRevision) >= 0
                if (accepted) nativePress = model
                return accepted
            }
            pressedRevision = chartRevision
            pressed = hit(e)
            return pressed != null
        }
        override fun onSingleTapUp(e: MotionEvent): Boolean {
            nativePress?.let { model ->
                nativePress = null
                if (model !== owner?.presentation) return false
                val slot = model.scene.event(NativeStorageOverview.UP, e.getPointerId(0).toLong(), e.x, e.y, nativeRevision)
                val category = visibleStorageCategories.getOrNull(slot) ?: return false
                owner?.openCategory?.invoke(category)
                return true
            }
            if (owner?.presentation?.frame != null) return false
            val released = hit(e)
            if (pressedRevision == chartRevision && released != null && released == pressed) owner?.openCategory?.invoke(released)
            pressed = null
            return released != null
        }
        override fun onLongPress(e: MotionEvent) = cancelNative()
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
            cancelNative()
            return false
        }
    }).apply {
        // Successive taps are independent, including after a tap in the hole.
        setOnDoubleTapListener(null)
    }

    private fun hit(event: MotionEvent): StorageCategory? {
        val weights = slices ?: return null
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
        val offset = degrees / 360.0 * weights.sum().toDouble()
        var end = 0L
        for ((index, bytes) in weights.withIndex()) {
            end += bytes
            if (bytes > 0 && offset < end) return visibleStorageCategories.getOrNull(index)
        }
        return null
    }

    init {
        orientation = VERTICAL
        addView(total, LayoutParams(-1, -2))
        // Each slice has an equivalent focusable legend row with its name, value and action.
        chart.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        chart.filterTouchesWhenObscured = true
        chart.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_CANCEL || event.actionMasked == MotionEvent.ACTION_POINTER_DOWN)
                cancelNative()
            taps.onTouchEvent(event)
        }
        chart.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> owner?.presentation?.let(::paintNative) }
        addView(chart, LayoutParams(-1, -2))
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        owner?.let(::bind)
    }

    override fun onDetachedFromWindow() {
        chartRevision++
        cancelNative()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != View.VISIBLE) cancelNative()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (!hasWindowFocus) cancelNative()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        cancelNative()
        super.onConfigurationChanged(newConfig)
        owner?.refreshPresentation?.invoke()
        owner?.let(::bind)
    }

    private fun paintNative(model: StorageOverviewPresentation): Boolean {
        model.geometry(chart)
        if (!model.sync(appearance.ui)) return false
        val frame = model.frame ?: return false
        if (paintedFrame !== frame) {
            chart.bindFrame(frame, appearance.ui.colors)
            paintedFrame = frame
        }
        return true
    }

    private fun bindNativeSummary(scene: NativeStorageOverview) {
        val bytes = scene.totals
        val title = when (scene.summary[0]) {
            NativeStorageOverview.TITLE_LOADING -> resources.getString(R.string.email_storage_calculating)
            NativeStorageOverview.TITLE_MEASURED -> resources.getString(R.string.storage_measured_files, context.storageSize(bytes[0]))
            NativeStorageOverview.TITLE_DATA -> resources.getString(R.string.storage_data_and_cache, context.storageSize(bytes[0]))
            else -> context.storageSize(null)
        }
        val parts = listOfNotNull(
            bytes[1].takeIf { it >= 0 }?.let { resources.getString(R.string.storage_android_data_breakdown,
                context.storageSize(it), context.storageSize(bytes[2])) },
            bytes[3].takeIf { it >= 0 }?.let { resources.getString(R.string.storage_android_package_total,
                context.storageSize(it), context.storageSize(bytes[4])) },
            bytes[5].takeIf { it >= 0 }?.let { resources.getString(R.string.storage_other_volumes_size, context.storageSize(it)) },
        )
        val flags = scene.summary[1]
        val partial = resources.getString(R.string.storage_partial_breakdown)
        val note = when {
            flags and NativeStorageOverview.UNAVAILABLE != 0 -> resources.getString(R.string.storage_android_unavailable)
            flags and NativeStorageOverview.PARTIAL != 0 -> partial
            else -> null
        }
        total.applyPalette(appearance.ui.colors.settingsControls)
        total.detailWithStatus = if (flags and NativeStorageOverview.RESERVE_PARTIAL != 0)
            (parts + partial).joinToString("\n") else ""
        total.bind(title, detail = (parts + listOfNotNull(note)).joinToString("\n"))
    }

    fun bind(preference: StorageUsagePreference) {
        if (owner !== preference) {
            cancelNative()
            chartRevision++
        }
        owner = preference
        val value = preference.usage
        appearance.refresh(checkColors = true)
        val ui = appearance.ui
        val layout = ui.appearance.settingsSelectors.retentionSection
        val model = preference.presentation
        if (model != null && model.sync(ui)) {
            val space = model.scene.spacing
            setPaddingRelative(space[0], space[1], space[0], space[1])
            chart.setPadding(0, space[1], 0, space[1])
            if (paintNative(model)) {
                bindNativeSummary(model.scene)
                return
            }
        }
        paintedFrame = null
        val side = (layout.sideInsetDp * ui.textDensity.density).toInt()
        val gap = (layout.stackedGapDp * ui.textDensity.density).roundToInt()
        setPaddingRelative(side, gap, side, gap)
        chart.setPadding(0, gap, 0, gap)
        val nonCache = value?.nonCacheDataBytes
        val cache = value?.cacheBytes
        val nextSlices = value?.categorySlices()
        if (slices != nextSlices) chartRevision++
        slices = nextSlices
        val buckets = if (nonCache != null && cache != null) listOf(nonCache, cache) else null
        if (nextSlices == null) {
            // Keep the same footprint while Android and the category scan report independently.
            chart.bind(emptyList(), ui.colors)
        } else {
            chart.bind(nextSlices, ui.colors, storageSliceColors(ui.colors).take(nextSlices.size))
        }
        val breakdown = buckets?.let {
            resources.getString(R.string.storage_android_data_breakdown, context.storageSize(it[0]), context.storageSize(it[1]))
        }
        val title = when {
            value == null -> resources.getString(R.string.email_storage_calculating)
            value.totalBytes == null -> context.storageSize(null)
            value.estimated -> resources.getString(R.string.storage_measured_files, context.storageSize(value.totalBytes))
            else -> resources.getString(R.string.storage_data_and_cache, context.storageSize(value.totalBytes))
        }
        val packageTotal = value?.installVolume?.let { stats ->
            value.installVolumeTotalBytes?.let { bytes -> resources.getString(R.string.storage_android_package_total,
                context.storageSize(bytes), context.storageSize(stats.code)) }
        }
        total.applyPalette(ui.colors.settingsControls)
        val note = when {
            value?.estimated == true -> resources.getString(R.string.storage_android_unavailable)
            value?.breakdownMatchesTotal == false -> resources.getString(R.string.storage_partial_breakdown)
            else -> null
        }
        val otherVolumes = value?.otherVolumesBytes?.takeIf { it > 0 }?.let {
            resources.getString(R.string.storage_other_volumes_size, context.storageSize(it))
        }
        val measuredDetails = listOfNotNull(breakdown, packageTotal, otherVolumes)
        total.detailWithStatus = if (measuredDetails.isNotEmpty() && value?.estimated == false) {
            (measuredDetails + resources.getString(R.string.storage_partial_breakdown)).joinToString("\n")
        } else ""
        total.bind(title, detail = (measuredDetails + listOfNotNull(note)).joinToString("\n"))
    }
}

/** The generic preference icon adopts the row's ink. A category marker keeps its chart color. */
class StorageCategoryPreference(context: Context, attrs: AttributeSet) : ReverbActionPreference(context, attrs) {
    private var nativeInk: Int? = null
    private var nativeDiameter = 0

    internal fun setNativeMarker(ink: Int, diameter: Int) {
        if (nativeInk == ink && nativeDiameter == diameter) return
        nativeInk = ink
        nativeDiameter = diameter
        notifyChanged()
    }

    internal var markerIndex: Int? = null
        set(value) {
            if (field == value && nativeInk == null) return
            nativeInk = null
            field = value
            notifyChanged()
        }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        val row = (holder.itemView as ViewGroup).descendants.filterIsInstance<org.smallthingz.ui.SettingsActionRow>().firstOrNull() ?: return
        val index = markerIndex
        var dot = row.findViewWithTag<View>(MARKER_TAG)
        val color = nativeInk ?: index?.let { storageSliceColors(context.nativeSemanticPalette().background)[it] }
        if (color == null || color == 0) {
            dot?.visibility = View.GONE
            return
        }
        val size = if (nativeInk != null) nativeDiameter else (14 * context.resources.displayMetrics.density).roundToInt()
        if (dot == null) {
            dot = View(context).apply {
                tag = MARKER_TAG
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL }
            }
            row.setAccessory(dot, FrameLayout.LayoutParams(size, size))
        } else if (dot.layoutParams.width != size || dot.layoutParams.height != size) {
            dot.layoutParams = FrameLayout.LayoutParams(size, size)
        }
        dot.visibility = View.VISIBLE
        (dot.background as GradientDrawable).setColor(color)
    }

    private companion object {
        const val MARKER_TAG = "storageCategoryMarker"
    }
}

/** Stable category order matches the legend. Unassigned always uses the final neutral ink. */
private val lightCategoryInks = listOf(
    0xFF285BB1.toInt(), 0xFFB15D00.toInt(), 0xFF008374.toInt(), 0xFFAC426B.toInt(),
    0xFF8845A0.toInt(), 0xFF617600.toInt(), 0xFF9B372C.toInt(), 0xFF657480.toInt(),
)
private val darkCategoryInks = listOf(
    0xFF72ACFF.toInt(), 0xFFF6AD55.toInt(), 0xFF48CEB4.toInt(), 0xFFFF91B9.toInt(),
    0xFFB69DFC.toInt(), 0xFFC2D96D.toInt(), 0xFFF3836D.toInt(), 0xFF99A7B4.toInt(),
)

internal fun storageSliceColors(colors: NativeColorScheme): List<Int> =
    storageSliceColors(colors.background)

private fun storageSliceColors(background: Int): List<Int> =
    if (ColorUtils.calculateLuminance(background) > 0.5) lightCategoryInks else darkCategoryInks
