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
import org.smallthingz.ui.NativeStorageOverview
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
    private var nativePress: StorageOverviewPresentation? = null
    private var nativeRevision = 0L
    private class FailedScene(val owner: StorageUsagePreference, val model: StorageOverviewPresentation)
    private var unavailable: FailedScene? = null
    private fun cancelNative() {
        nativePress?.scene?.event(NativeStorageOverview.CANCEL, 0L, 0f, 0f, nativeRevision)
        nativePress = null
    }
    private val taps = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean {
            cancelNative()
            val model = owner?.presentation ?: return false
            // The adapter may have rebound a newer scene before Android paints it.
            val drawn = chart.drawnFrame ?: return false
            if (drawn !== model.frame) return false
            nativeRevision = drawn.revision
            val accepted = model.scene.event(NativeStorageOverview.DOWN, e.getPointerId(0).toLong(),
                e.x, e.y, nativeRevision) >= 0
            if (accepted) nativePress = model
            return accepted
        }
        override fun onSingleTapUp(e: MotionEvent): Boolean {
            val model = nativePress ?: return false
            nativePress = null
            if (model !== owner?.presentation) return false
            val slot = model.scene.event(NativeStorageOverview.UP, e.getPointerId(0).toLong(), e.x, e.y, nativeRevision)
            val category = visibleStorageCategories.getOrNull(slot) ?: return false
            owner?.openCategory?.invoke(category)
            return true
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
        chart.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val preference = owner ?: return@addOnLayoutChangeListener
            preference.presentation?.let { if (!paintNative(it)) showUnavailable(preference, it) }
        }
        addView(chart, LayoutParams(-1, -2))
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        owner?.let(::bind)
    }

    override fun onDetachedFromWindow() {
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
        statusMeasure.dispatchConfigurationChanged(newConfig)
        super.onConfigurationChanged(newConfig)
        owner?.refreshPresentation?.invoke()
        owner?.let(::bind)
    }

    private fun paintNative(model: StorageOverviewPresentation): Boolean {
        model.geometry(chart)
        if (!model.sync(context)) return false
        val frame = model.frame ?: return false
        chart.bindFrame(frame)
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
        detailWithStatus = if (flags and NativeStorageOverview.RESERVE_PARTIAL != 0)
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
        cancelNative()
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
            cancelNative()
            unavailable = null
        }
        owner = preference
        val model = preference.presentation
        if (model == null) {
            // The Preference holder may bind before the fragment installs its scene.
            unavailable = null
            cancelNative()
            chart.bindFrame(null)
            chart.visibility = View.INVISIBLE
            detailWithStatus = ""
            total.bind(resources.getString(R.string.email_storage_calculating), "", null)
            return
        }
        if (model.sync(context)) {
            val space = model.scene.spacing
            setPaddingRelative(space[0], space[1], space[0], space[1])
            chart.setPadding(0, space[1], 0, space[1])
            if (paintNative(model)) {
                unavailable = null
                chart.visibility = View.VISIBLE
                bindNativeSummary(model.scene)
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
