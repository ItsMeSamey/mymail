package app.smallthings.email.legacy.ui.settings.general

import android.content.Context
import android.content.res.Configuration
import android.graphics.drawable.GradientDrawable
import android.text.format.Formatter
import android.util.AttributeSet
import android.view.View
import android.widget.FrameLayout
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.ui.settings.SettingsRowAppearance
import java.text.NumberFormat
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeSettingsRow
import smallthingz.ui.mail.MailStorageChart

class StorageUsagePreference(context: Context, attrs: AttributeSet) : Preference(context, attrs) {
    internal var usage: StorageUsage? = null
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
        content.bind(usage)
    }
}

private class StorageUsageContent(context: Context) : FrameLayout(context) {
    private val appearance = SettingsRowAppearance(context)
    private val surface get() = appearance.ui.appearance.groupSurfaces.settingsGroup
    private val group = surface.create(context)
    private val chart = MailStorageChart(context)
    private val categories = listOf(
        R.string.email_storage_mail_database,
        R.string.email_storage_attachments,
        R.string.email_storage_remote_images,
    )
    private val rows = categories.map { NativeSettingsRow(context, appearance.ui.colors.settingsControls) }
    private val markers = rows.map { row ->
        val marker = View(context)
        marker.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        val size = (MARKER_DP * resources.displayMetrics.density).toInt()
        row.setAccessory(marker, FrameLayout.LayoutParams(size, size))
        marker
    }
    private var usage: StorageUsage? = null

    init {
        addView(group, LayoutParams(-1, -2))
        chart.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        group.addRow(chart, NativeGroupLayout.LayoutParams(-1, -2))
        rows.forEachIndexed { index, row ->
            group.addRow(row, NativeGroupLayout.LayoutParams(-1, -2).apply { dividerTop = index > 0 })
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        bind(usage)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        bind(usage)
    }

    fun bind(value: StorageUsage?) {
        usage = value
        appearance.refresh(checkColors = true)
        val ui = appearance.ui
        surface.bind(group, ui.colors)
        val layout = ui.appearance.settingsSelectors.retentionSection
        val side = (layout.sideInsetDp * ui.textDensity.density).toInt()
        setPaddingRelative(side, 0, side, (layout.stackedGapDp * ui.textDensity.density).toInt())
        val measured = value?.categoryBytes?.takeIf { it.all { bytes -> bytes != null } }?.filterNotNull()
        val total = measured?.sum()?.toDouble()
        chart.visibility = if (measured == null) View.GONE else View.VISIBLE
        if (measured != null) chart.bind(measured, ui.colors)

        val percentages = NumberFormat.getPercentInstance(resources.configuration.locales[0])
        rows.forEachIndexed { index, row ->
            val bytes = value?.categoryBytes?.get(index)
            val text = when {
                value == null -> resources.getString(R.string.email_storage_calculating)
                bytes == null -> resources.getString(R.string.email_storage_unavailable)
                total == null -> Formatter.formatFileSize(context, bytes)
                else -> resources.getString(
                    R.string.email_storage_size_and_share,
                    Formatter.formatFileSize(context, bytes),
                    percentages.format(if (total > 0) bytes / total else 0.0),
                )
            }
            row.applyPalette(ui.colors.settingsControls)
            row.bind(resources.getString(categories[index]), detail = text)
            markers[index].apply {
                visibility = if (measured == null) View.GONE else View.VISIBLE
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(MailStorageChart.categoryColor(index, ui.colors))
                }
            }
        }
    }

    private companion object {
        const val MARKER_DP = 8
    }
}
