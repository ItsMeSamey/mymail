package app.smallthings.email.legacy.ui.settings

import app.smallthings.email.legacy.ui.settings.general.ReverbSectionTitle
import android.view.View
import app.smallthings.email.android.R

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
