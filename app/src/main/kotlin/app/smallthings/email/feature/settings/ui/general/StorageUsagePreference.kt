package app.smallthings.email.legacy.ui.settings.general

import android.content.Context
import android.content.res.Configuration
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.view.ViewGroup
import androidx.core.view.descendants
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import app.smallthings.email.android.R
import org.smallthingz.ui.NativeSettingsLabel
import org.smallthingz.ui.SettingsActionRow

class StorageUsagePreference(context: Context, attrs: AttributeSet) : Preference(context, attrs) {
    internal var presentation: StorageOverviewPresentation? = null
        set(value) {
            if (field === value) return
            field = value
            notifyChanged()
        }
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
    private val chart = StorageChartView(context)
    private val total = SettingsActionRow(context, androidx.appcompat.R.attr.isLightTheme)
    private val statusMeasure = NativeSettingsLabel(context, NativeSettingsLabel.Role.ACTION_DETAIL,
        androidx.appcompat.R.attr.isLightTheme)
    private var detailWithStatus = ""

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val available = total.detailView.measuredWidth
        val reserved = if (detailWithStatus.isEmpty() || available <= 0) 0 else {
            statusMeasure.layoutDirection = layoutDirection
            statusMeasure.textDirection = total.detailView.textDirection
            statusMeasure.setLabel(detailWithStatus)
            statusMeasure.measure(MeasureSpec.makeMeasureSpec(available, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            statusMeasure.measuredHeight
        }
        if (total.detailView.minHeight != reserved) {
            total.detailView.minHeight = reserved
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }

    private var owner: StorageUsagePreference? = null
    private data class Press(
        val model: StorageOverviewPresentation,
        val revision: Long,
        val pointer: Int,
        val category: StorageCategory,
    )
    private var press: Press? = null
    private class FailedScene(val owner: StorageUsagePreference, val model: StorageOverviewPresentation)
    private var unavailable: FailedScene? = null
    private fun cancelPress() {
        press = null
    }
    private val taps = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean {
            cancelPress()
            val model = owner?.presentation ?: return false
            val drawn = chart.drawnFrame ?: return false
            if (drawn !== model.frame || drawn.geometry != chart.geometry()) return false
            val category = drawn.hit(e.x, e.y) ?: return false
            press = Press(model, drawn.revision, e.getPointerId(0), category)
            return true
        }
        override fun onSingleTapUp(e: MotionEvent): Boolean {
            val down = press ?: return false
            cancelPress()
            val frame = down.model.frame ?: return false
            if (down.model !== owner?.presentation || down.pointer != e.getPointerId(0) ||
                down.revision != frame.revision || frame.geometry != chart.geometry() ||
                frame.hit(e.x, e.y) != down.category
            ) return false
            owner?.openCategory?.invoke(down.category)
            return true
        }
        override fun onLongPress(e: MotionEvent) = cancelPress()
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
            cancelPress()
            return false
        }
    }).apply {
        // Successive taps are independent, including after a tap in the hole.
        setOnDoubleTapListener(null)
    }

    init {
        orientation = VERTICAL
        addView(total, LayoutParams(-1, -2))
        // Each slice has an equivalent focusable legend row with its name, value and action.
        chart.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        chart.filterTouchesWhenObscured = true
        chart.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_CANCEL || event.actionMasked == MotionEvent.ACTION_POINTER_DOWN)
                cancelPress()
            taps.onTouchEvent(event)
        }
        chart.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val preference = owner ?: return@addOnLayoutChangeListener
            preference.presentation?.let { if (!paintChart(it)) showUnavailable(preference, it) }
        }
        addView(chart, LayoutParams(-1, -2))
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        owner?.let(::bind)
    }

    override fun onDetachedFromWindow() {
        cancelPress()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != View.VISIBLE) cancelPress()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (!hasWindowFocus) cancelPress()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        cancelPress()
        statusMeasure.dispatchConfigurationChanged(newConfig)
        super.onConfigurationChanged(newConfig)
        owner?.refreshPresentation?.invoke()
        owner?.let(::bind)
    }

    private fun paintChart(model: StorageOverviewPresentation): Boolean {
        model.geometry(chart)
        if (!model.sync(context)) return false
        val frame = model.frame ?: return false
        chart.bindFrame(frame)
        return true
    }

    private fun bindSummary(reading: StorageOverview?) {
        val title = when {
            reading == null -> resources.getString(R.string.email_storage_calculating)
            reading.totalBytes == null -> context.storageSize(null)
            reading.estimated -> resources.getString(R.string.storage_measured_files, context.storageSize(reading.totalBytes))
            else -> resources.getString(R.string.storage_data_and_cache, context.storageSize(reading.totalBytes))
        }
        val parts = listOfNotNull(
            reading?.nonCacheDataBytes?.let { resources.getString(R.string.storage_android_data_breakdown,
                context.storageSize(it), context.storageSize(reading.cacheBytes)) },
            reading?.installVolumeTotalBytes?.let { resources.getString(R.string.storage_android_package_total,
                context.storageSize(it), context.storageSize(reading.installVolume?.code)) },
            reading?.otherVolumesBytes?.takeIf { it > 0 }?.let {
                resources.getString(R.string.storage_other_volumes_size, context.storageSize(it))
            },
        )
        val partial = resources.getString(R.string.storage_partial_breakdown)
        val note = when {
            reading == null -> null
            reading.estimated -> resources.getString(R.string.storage_android_unavailable)
            !reading.breakdownMatchesTotal -> partial
            else -> null
        }
        detailWithStatus = if (reading?.estimated == false && parts.isNotEmpty())
            (parts + partial).joinToString("\n") else ""
        total.bind(title, (parts + listOfNotNull(note)).joinToString("\n"), null)
    }

    private fun showUnavailable(preference: StorageUsagePreference, model: StorageOverviewPresentation) {
        if (owner !== preference || preference.presentation !== model) return
        val title = context.storageSize(null)
        if (unavailable?.model === model) {
            // Re-resolve local labels even when the same failed model survives a configuration change.
            if (total.titleView.text.toString() != title) total.bind(title, "", null)
            return
        }
        val failure = FailedScene(preference, model)
        unavailable = failure
        cancelPress()
        chart.bindFrame(null)
        chart.visibility = View.GONE
        detailWithStatus = ""
        total.bind(title, "", null)
        // A holder bind or layout must not dispatch adapter changes for other preference rows.
        main.post {
            if (unavailable === failure && owner === failure.owner && failure.owner.presentation === failure.model) {
                failure.owner.refreshPresentation?.invoke()
            }
        }
    }

    fun bind(preference: StorageUsagePreference) {
        if (owner !== preference) {
            cancelPress()
            unavailable = null
        }
        owner = preference
        val model = preference.presentation
        if (model == null) {
            // The Preference holder may bind before the fragment installs its scene.
            unavailable = null
            cancelPress()
            chart.bindFrame(null)
            chart.visibility = View.INVISIBLE
            detailWithStatus = ""
            total.bind(resources.getString(R.string.email_storage_calculating), "", null)
            return
        }
        if (model.sync(context)) {
            setPaddingRelative(model.side, model.gap, model.side, model.gap)
            chart.setPadding(0, model.gap, 0, model.gap)
            if (paintChart(model)) {
                unavailable = null
                chart.visibility = View.VISIBLE
                bindSummary(model.reading)
                return
            }
        }
        showUnavailable(preference, model)
    }

    private companion object {
        val main = Handler(Looper.getMainLooper())
    }
}

/** The generic preference icon adopts the row's ink. A category marker keeps its chart color. */
class StorageCategoryPreference(context: Context, attrs: AttributeSet) : ReverbActionPreference(context, attrs) {
    private var nativeInk = 0
    private var nativeDiameter = 0

    internal fun setNativeMarker(ink: Int, diameter: Int) {
        if (nativeInk == ink && nativeDiameter == diameter) return
        nativeInk = ink
        nativeDiameter = diameter
        notifyChanged()
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        val row = (holder.itemView as ViewGroup).descendants.filterIsInstance<org.smallthingz.ui.SettingsActionRow>().firstOrNull() ?: return
        var dot = row.findViewWithTag<View>(MARKER_TAG)
        val color = nativeInk
        if (color == 0) {
            dot?.visibility = View.GONE
            return
        }
        val size = nativeDiameter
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
