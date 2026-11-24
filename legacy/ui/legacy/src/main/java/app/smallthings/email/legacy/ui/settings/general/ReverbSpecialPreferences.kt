package app.smallthings.email.legacy.ui.settings.general

import android.content.Context
import android.content.res.Configuration
import android.util.AttributeSet
import android.view.View
import android.widget.FrameLayout
import androidx.preference.PreferenceViewHolder
import androidx.preference.SeekBarPreference
import app.smallthings.email.core.ui.theme.api.ReverbUiEnvironment
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.ui.settings.SettingsRowAppearance
import smallthingz.ui.components.NativeGroupEdges
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeSettingsRow
import smallthingz.ui.components.NativeSlider
import smallthingz.ui.components.NativeSliderKeyboardPolicy

internal interface ReverbPanelContent {
    fun bindEdges(first: Boolean, last: Boolean)
}

/** AndroidX retains min/max, increment, cancellation and commit timing; NativeSlider supplies the control. */
class ReverbSeekBarPreference @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
    defStyleAttr: Int = androidx.preference.R.attr.seekBarPreferenceStyle, defStyleRes: Int = 0,
) : SeekBarPreference(context, attrs, defStyleAttr, defStyleRes) {
    init { layoutResource = R.layout.preference_reverb }
    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        val container = holder.findViewById(R.id.reverb_preference_content) as FrameLayout
        val content = (container.getChildAt(0) as? ReverbSliderPreferenceView) ?:
            ReverbSliderPreferenceView(container.context, holder.initialRowAppearance(container.context)).also {
                container.removeAllViews()
                container.addView(it, FrameLayout.LayoutParams(-1, -2))
            }
        super.onBindViewHolder(holder)
        holder.isDividerAllowedAbove = false
        holder.isDividerAllowedBelow = false
        holder.itemView.isFocusable = false
        holder.itemView.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        content.refreshAppearance(checkColors = true)
    }
}

private class ReverbSliderPreferenceView(context: Context, initialUi: ReverbUiEnvironment?) :
    FrameLayout(context), ReverbPanelContent {
    private val appearance = SettingsRowAppearance(context, initialUi)
    private val initial = appearance.ui
    private val group = initial.appearance.groupSurfaces.settingsGroup.create(context)
    private val row = NativeSettingsRow(context, initial.colors.settingsControls)
    private val slider = NativeSlider(context, initial.colors.settingsControls)
    private var edges = NativeGroupEdges(true, true)

    init {
        row.titleView.id = android.R.id.title
        row.detailView.id = android.R.id.summary
        row.valueView.id = androidx.preference.R.id.seekbar_value
        slider.id = androidx.preference.R.id.seekbar
        row.titleView.labelFor = slider.id
        slider.setKeyboardPolicy(NativeSliderKeyboardPolicy.NATIVE_INTEGER)
        slider.filterTouchesWhenObscured = true
        group.addRow(row, NativeGroupLayout.LayoutParams(-1, -2))
        group.addRow(slider, NativeGroupLayout.LayoutParams(-1, -2))
        addView(group, LayoutParams(-1, -2))
        bindAppearance()
    }

    override fun bindEdges(first: Boolean, last: Boolean) {
        if (first == edges.first && last == edges.last) return
        edges = NativeGroupEdges(first, last)
        bindEdgesAndPadding()
    }

    fun refreshAppearance(checkColors: Boolean = false) {
        if (appearance.refresh(checkColors)) bindAppearance()
    }

    private fun bindEdgesAndPadding() {
        val ui = appearance.ui
        val layout = ui.appearance.settingsSelectors.retentionSection
        val side = (layout.sideInsetDp * ui.textDensity.density).toInt()
        setPaddingRelative(side, 0, side, if (edges.last) (layout.stackedGapDp * ui.textDensity.density).toInt() else 0)
        val sliderParams = slider.layoutParams as NativeGroupLayout.LayoutParams
        if (sliderParams.marginStart != side || sliderParams.marginEnd != side) {
            sliderParams.marginStart = side
            sliderParams.marginEnd = side
            slider.layoutParams = sliderParams
        }
        group.setJoinedEdges(edges)
    }

    private fun bindAppearance() {
        bindEdgesAndPadding()
        val ui = appearance.ui
        ui.appearance.groupSurfaces.settingsGroup.bind(group, ui.colors)
        group.setJoinedSeparatorColor(ui.colors.border)
        row.applyPalette(ui.colors.settingsControls)
        slider.applyPalette(ui.colors.settingsControls)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshAppearance(checkColors = true)
    }
}
