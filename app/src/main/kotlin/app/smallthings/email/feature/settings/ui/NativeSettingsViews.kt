package app.smallthings.email.legacy.ui.settings

import androidx.appcompat.R as AppCompatR
import android.content.Context
import android.content.res.Configuration
import android.widget.FrameLayout
import app.smallthings.email.core.ui.theme.api.ReverbUiEnvironment
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import android.view.View
import android.view.ViewGroup
import app.smallthings.email.android.R
import org.smallthingz.ui.NativeSettingsLabel
import smallthingz.ui.text.NativeTypographyRole
import smallthingz.ui.text.view.ParagraphView
import kotlin.math.roundToInt

/** Holder-local typography and palette. Recheck resource colors when a detached window returns. */
internal class SettingsRowAppearance(private val context: Context, initial: ReverbUiEnvironment? = null) {
    var ui = initial ?: context.reverbUiEnvironment()
        private set
    private var configuration = Configuration(context.resources.configuration)

    fun refresh(checkColors: Boolean = false): Boolean {
        val current = context.resources.configuration
        val dark = context.nativeThemeIsDark()
        if (configuration == current && ui.darkTheme == dark &&
            (!checkColors || ui.appearance.resolveColorScheme(context, dark) == ui.colors)
        ) return false
        configuration = Configuration(current)
        ui = context.reverbUiEnvironment()
        return true
    }
}

internal fun ViewGroup.addNativeSettingsEmptyState(): ParagraphView {
    val ui = context.reverbUiEnvironment()
    val spacing = ui.appearance.settingsSelectors.retentionSection
    val side = (spacing.sideInsetDp * ui.textDensity.density).roundToInt()
    val gap = (spacing.stackedGapDp * ui.textDensity.density).roundToInt()
    return ParagraphView(context, ui.appearance.typography[NativeTypographyRole.BODY_MEDIUM],
        ui.textDensity, ui.fontResolver, ui.colors.muted).apply {
        setPaddingRelative(side, gap, side, gap)
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        visibility = View.GONE
        addView(this, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }
}

interface NativeSettingsPanelItem {
    var panelFirst: Boolean
    var panelLast: Boolean
}

internal fun updateNativeSettingsPanelEdges(items: List<*>) {
    val accounts = items.filterIsInstance<AccountItem>()
    accounts.forEachIndexed { index, item ->
        item.canMoveUp = item.isDraggable && index > 0
        item.canMoveDown = item.isDraggable && index < accounts.lastIndex
    }
    items.forEachIndexed { index, item ->
        if (item is NativeSettingsPanelItem) {
            item.panelFirst = items.getOrNull(index - 1) !is NativeSettingsPanelItem
            item.panelLast = items.getOrNull(index + 1) !is NativeSettingsPanelItem
        }
    }
}

internal fun createReverbSettingsSectionTitle(original: View): View =
    ReverbSettingsHeader(original.context).apply { layoutParams = original.layoutParams }

private class ReverbSettingsHeader(context: Context) : FrameLayout(context) {
    private val initial = context.reverbUiEnvironment()
    private val label = NativeSettingsLabel(context, NativeSettingsLabel.Role.SECTION_TITLE, AppCompatR.attr.isLightTheme).apply { id = R.id.text }

    init {
        addView(label, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        androidx.core.view.ViewCompat.setAccessibilityHeading(label, true)
        bindAppearance(initial)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        bindAppearance(context.reverbUiEnvironment())
    }

    private fun bindAppearance(ui: ReverbUiEnvironment) {
        val layout = ui.appearance.settingsSelectors
        val side = (layout.recordingSection.sideInsetDp * ui.textDensity.density).toInt()
        setPaddingRelative(side, (layout.recordingSection.titleTopInsetDp * ui.textDensity.density).toInt(),
            side, (layout.retentionSection.stackedGapDp * ui.textDensity.density).toInt())
    }
}
