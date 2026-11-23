package app.smallthings.email.legacy.ui.settings.general

import android.content.Context
import android.content.res.Configuration
import android.util.AttributeSet
import android.view.View
import android.widget.FrameLayout
import androidx.preference.PreferenceViewHolder
import androidx.preference.SeekBarPreference
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.legacy.ui.R
import com.takisoft.preferencex.ColorPickerPreference
import com.takisoft.preferencex.TimePickerPreference
import smallthingz.ui.components.NativeGroupEdges
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeSettingsRow
import smallthingz.ui.components.NativeSlider
import smallthingz.ui.components.NativeSliderKeyboardPolicy

internal interface ReverbPanelContent {
    fun bindEdges(first: Boolean, last: Boolean)
}

class ReverbTimePreference @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
    defStyleAttr: Int = androidx.preference.R.attr.dialogPreferenceStyle, defStyleRes: Int = 0,
) : TimePickerPreference(context, attrs, defStyleAttr, defStyleRes) {
    init { layoutResource = R.layout.preference_reverb }
    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        bindNative(holder, this)
    }
}

class ReverbColorPreference @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
    defStyleAttr: Int = androidx.preference.R.attr.dialogPreferenceStyle, defStyleRes: Int = 0,
) : ColorPickerPreference(context, attrs, defStyleAttr, defStyleRes) {
    init { layoutResource = R.layout.preference_reverb; widgetLayoutResource = 0 }
    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        // The original swatch renderer must exist before its library owner binds the current color.
        bindNative(holder, this)
        super.onBindViewHolder(holder)
        bindNative(holder, this)
    }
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
            ReverbSliderPreferenceView(container.context).also {
                container.removeAllViews()
                container.addView(it, FrameLayout.LayoutParams(-1, -2))
            }
        super.onBindViewHolder(holder)
        holder.isDividerAllowedAbove = false
        holder.isDividerAllowedBelow = false
        holder.itemView.isFocusable = false
        holder.itemView.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        content.bindAppearance()
    }
}

private class ReverbSliderPreferenceView(context: Context) : FrameLayout(context), ReverbPanelContent {
    private val initial = context.reverbUiEnvironment()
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
        edges = NativeGroupEdges(first, last)
        bindAppearance()
    }

    fun bindAppearance() {
        val ui = context.reverbUiEnvironment()
        val layout = ui.appearance.settingsSelectors.retentionSection
        val side = (layout.sideInsetDp * ui.textDensity.density).toInt()
        setPaddingRelative(side, 0, side, if (edges.last) (layout.stackedGapDp * ui.textDensity.density).toInt() else 0)
        val sliderParams = slider.layoutParams as NativeGroupLayout.LayoutParams
        sliderParams.marginStart = side
        sliderParams.marginEnd = side
        slider.layoutParams = sliderParams
        ui.appearance.groupSurfaces.settingsGroup.bind(group, ui.colors)
        group.setJoinedEdges(edges)
        group.setJoinedSeparatorColor(ui.colors.border)
        row.applyPalette(ui.colors.settingsControls)
        slider.applyPalette(ui.colors.settingsControls)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        bindAppearance()
    }
}
