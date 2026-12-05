package app.smallthings.email.legacy.ui.settings

import app.smallthings.email.legacy.ui.settings.general.ReverbSectionTitle
import android.content.Context
import android.content.res.Configuration
import app.smallthings.email.core.ui.theme.api.ReverbUiEnvironment
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import android.view.View
import app.smallthings.email.android.R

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
    ReverbSectionTitle(original.context, "", R.id.text).apply { original.layoutParams?.let { layoutParams = it } }
