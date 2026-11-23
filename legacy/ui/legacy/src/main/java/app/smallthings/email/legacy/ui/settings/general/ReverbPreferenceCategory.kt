package app.smallthings.email.legacy.ui.settings.general

import android.content.Context
import android.content.res.Configuration
import android.util.AttributeSet
import android.view.View
import android.widget.FrameLayout
import androidx.core.view.ViewCompat
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceViewHolder
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.legacy.ui.R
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
        val content = (container.getChildAt(0) as? ReverbSectionTitle) ?: ReverbSectionTitle(container.context).also {
            container.removeAllViews()
            container.addView(it, FrameLayout.LayoutParams(-1, -2))
        }
        content.bind(title?.toString().orEmpty())
    }
}

private class ReverbSectionTitle(context: Context) : FrameLayout(context) {
    private val initial = context.reverbUiEnvironment()
    private val label = ParagraphView(context, initial.appearance.settingsSelectors.sectionTitle,
        initial.textDensity, initial.fontResolver, initial.colors.ink)

    init {
        addView(label, LayoutParams(-1, -2))
        ViewCompat.setAccessibilityHeading(label, true)
    }

    fun bind(value: String) {
        label.setText(value)
        bindAppearance()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        bindAppearance()
    }

    private fun bindAppearance() {
        val ui = context.reverbUiEnvironment()
        val layout = ui.appearance.settingsSelectors
        label.setTypography(layout.sectionTitle, ui.textDensity, ui.fontResolver)
        label.animateTextColor(ui.colors.ink)
        val side = (layout.recordingSection.sideInsetDp * ui.textDensity.density).toInt()
        setPaddingRelative(side, (layout.recordingSection.titleTopInsetDp * ui.textDensity.density).toInt(),
            side, (layout.retentionSection.stackedGapDp * ui.textDensity.density).toInt())
    }
}
