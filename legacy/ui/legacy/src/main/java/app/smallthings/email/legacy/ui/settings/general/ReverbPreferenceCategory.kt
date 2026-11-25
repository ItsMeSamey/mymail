package app.smallthings.email.legacy.ui.settings.general

import android.content.Context
import android.content.res.Configuration
import android.util.AttributeSet
import android.view.View
import android.widget.FrameLayout
import androidx.core.view.ViewCompat
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceViewHolder
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.ui.settings.SettingsRowAppearance
import smallthingz.ui.text.view.ParagraphView

class ReverbPreferenceCategory @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
    defStyleAttr: Int = androidx.preference.R.attr.preferenceCategoryStyle, defStyleRes: Int = 0,
) : PreferenceCategory(context, attrs, defStyleAttr, defStyleRes) {
    init { layoutResource = R.layout.preference_reverb }
    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        holder.isDividerAllowedAbove = false
        holder.isDividerAllowedBelow = false
        holder.itemView.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        val container = holder.findViewById(R.id.reverb_preference_content) as FrameLayout
        val value = title?.toString().orEmpty()
        val content = container.getChildAt(0) as? ReverbSectionTitle
        if (content == null) {
            container.removeAllViews()
            container.addView(ReverbSectionTitle(container.context, value), FrameLayout.LayoutParams(-1, -2))
        } else {
            content.bind(value)
        }
    }
}

private class ReverbSectionTitle(context: Context, title: String) : FrameLayout(context) {
    private val appearance = SettingsRowAppearance(context)
    private val label = appearance.ui.let { ui ->
        ParagraphView(context, ui.appearance.settingsSelectors.sectionTitle, ui.textDensity, ui.fontResolver, ui.colors.ink)
    }
    private var refreshOnAttach = false

    init {
        addView(label, LayoutParams(-1, -2))
        ViewCompat.setAccessibilityHeading(label, true)
        label.setText(title)
        bindAppearance()
    }

    fun bind(value: String) {
        label.setText(value)
        refreshAppearance()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (refreshOnAttach) {
            refreshOnAttach = false
            refreshAppearance()
        }
    }

    override fun onDetachedFromWindow() {
        refreshOnAttach = true
        super.onDetachedFromWindow()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshAppearance()
    }

    private fun refreshAppearance() {
        if (appearance.refresh(checkColors = true)) bindAppearance()
    }

    private fun bindAppearance() {
        val ui = appearance.ui
        val layout = ui.appearance.settingsSelectors
        label.setTypography(layout.sectionTitle, ui.textDensity, ui.fontResolver)
        label.animateTextColor(ui.colors.ink)
        val side = (layout.recordingSection.sideInsetDp * ui.textDensity.density).toInt()
        setPaddingRelative(side, (layout.recordingSection.titleTopInsetDp * ui.textDensity.density).toInt(),
            side, (layout.retentionSection.stackedGapDp * ui.textDensity.density).toInt())
    }
}
