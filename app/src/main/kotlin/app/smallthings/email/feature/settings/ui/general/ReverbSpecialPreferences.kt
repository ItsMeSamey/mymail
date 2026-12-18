package app.smallthings.email.legacy.ui.settings.general

import android.content.Context
import android.content.res.Configuration
import android.util.AttributeSet
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.appcompat.R as AppCompatR
import androidx.preference.PreferenceViewHolder
import androidx.preference.SeekBarPreference
import app.smallthings.email.android.R
import app.smallthings.email.core.ui.theme.api.nativeReaderPalette
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import org.smallthingz.ui.MailFormGroup
import org.smallthingz.ui.NativeSettingsLabel
import org.smallthingz.ui.SettingsActionRow
import org.smallthingz.ui.SettingsIntegerSlider
import kotlin.math.roundToInt

/** AndroidX owns persistence and keyboard increments. The shared slider owns input and placement. */
class ReverbSeekBarPreference @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
    defStyleAttr: Int = androidx.preference.R.attr.seekBarPreferenceStyle, defStyleRes: Int = 0,
) : SeekBarPreference(context, attrs, defStyleAttr, defStyleRes) {
    init { layoutResource = R.layout.preference_reverb }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        val container = holder.findViewById(R.id.reverb_preference_content) as FrameLayout
        val content = (container.getChildAt(0) as? ReverbSliderPreferenceView) ?: ReverbSliderPreferenceView(container.context).also {
            container.removeAllViews()
            container.addView(it, FrameLayout.LayoutParams(-1, -2))
        }
        super.onBindViewHolder(holder)
        holder.isDividerAllowedAbove = false
        holder.isDividerAllowedBelow = false
        holder.itemView.isFocusable = false
        holder.itemView.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        content.refreshAppearance()
    }
}

private class ReverbSliderPreferenceView(context: Context) : FrameLayout(context), ReverbPanelContent {
    private val light = AppCompatR.attr.isLightTheme
    private val group = MailFormGroup(context)
    private val row = SettingsActionRow(context, light)
    private val slider = SettingsIntegerSlider(context, light)
    private var first = true
    private var last = true

    init {
        row.bind("", null, null)
        row.titleView.id = android.R.id.title
        row.detailView.id = android.R.id.summary
        val value = NativeSettingsLabel(context, NativeSettingsLabel.Role.ACTION_DETAIL, light).apply {
            id = androidx.preference.R.id.seekbar_value
        }
        row.setAccessory(value, LayoutParams(-2, -2))
        slider.id = androidx.preference.R.id.seekbar
        row.titleView.labelFor = slider.id
        group.addView(row, LinearLayout.LayoutParams(-1, -2))
        group.addView(slider, LinearLayout.LayoutParams(-1, -2))
        addView(group, LayoutParams(-1, -2))
        refreshAppearance()
    }

    override fun bindEdges(first: Boolean, last: Boolean) {
        this.first = first
        this.last = last
        group.setEdges(first, last)
        row.setEdges(first, false)
        bindSpacing()
    }

    private fun bindSpacing() {
        val density = resources.displayMetrics.density
        val side = (16 * density).roundToInt()
        setPaddingRelative(side, 0, side, if (last) (8 * density).roundToInt() else 0)
        val params = slider.layoutParams as LinearLayout.LayoutParams
        if (params.marginStart != side || params.marginEnd != side) {
            params.marginStart = side
            params.marginEnd = side
            slider.layoutParams = params
        }
    }

    fun refreshAppearance() {
        bindEdges(first, last)
        group.bindPalette(context.nativeReaderPalette(), context.nativeThemeIsDark())
        row.refreshMaterial()
        slider.bindAppearance()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshAppearance()
    }
}
