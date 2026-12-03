package app.smallthings.email.legacy.ui.settings

import android.view.View
import android.widget.FrameLayout
import app.smallthings.email.android.R
import app.smallthings.email.core.ui.theme.api.ReverbDropdownOwner
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.legacy.ui.settings.general.GeneralSettingsDataStore
import app.smallthings.email.legacy.ui.settings.general.LANGUAGE_SETTING_KEY
import app.smallthings.email.legacy.ui.settings.general.supportedAppLanguages
import com.mikepenz.fastadapter.FastAdapter
import com.mikepenz.fastadapter.items.AbstractItem
import smallthingz.ui.common.DropdownContent
import smallthingz.ui.common.DropdownField
import smallthingz.ui.components.NativeGroupLayout

internal class SettingsLanguageItem(
    private val settings: GeneralSettingsDataStore,
    private val dropdowns: ReverbDropdownOwner,
) : AbstractItem<SettingsLanguageItem.ViewHolder>() {
    override var identifier = Long.MIN_VALUE + 1
    override val type = R.id.settings_list_language_item
    override val layoutRes = R.layout.text_icon_list_item
    override var isSelectable = false

    override fun getViewHolder(v: View) = ViewHolder(v as FrameLayout)

    class ViewHolder(private val container: FrameLayout) : FastAdapter.ViewHolder<SettingsLanguageItem>(container) {
        private var field: DropdownField<String>? = null

        override fun bindView(item: SettingsLanguageItem, payloads: List<Any>) {
            unbindView(item)
            val context = container.context
            val ui = context.reverbUiEnvironment()
            val panel = ui.appearance.groupSurfaces.settingsGroup
            val group = panel.create(context)
            val spacing = ui.appearance.settingsSelectors.retentionSection
            val side = (spacing.sideInsetDp * ui.textDensity.density).toInt()
            val gap = (spacing.stackedGapDp * ui.textDensity.density).toInt()
            container.isClickable = false
            container.isFocusable = false
            container.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            container.setPaddingRelative(side, 0, side, gap)
            val languages = supportedAppLanguages(context.resources)
            val label = context.getString(R.string.settings_language_label)
            fun current() = item.settings.getString(LANGUAGE_SETTING_KEY, "").orEmpty()
            fun content(value: String) = DropdownContent(label, value, languages.keys.toList()) {
                languages[it] ?: it
            }
            var displayed = current()
            val dropdown = item.dropdowns.field(context, content(displayed)) { selected ->
                val bound = field
                if (bound == null || group.parent !== container || !container.isShown || !container.hasWindowFocus()) {
                    return@field
                }
                val previous = current()
                if (previous == displayed && selected != previous && selected in languages) {
                    item.settings.putString(LANGUAGE_SETTING_KEY, selected)
                }
                displayed = current()
                field?.bind(content(displayed))
            }
            dropdown.view.id = R.id.settings_list_language_item
            dropdown.view.filterTouchesWhenObscured = true
            group.addRow(dropdown.view, NativeGroupLayout.LayoutParams(-1, -2))
            panel.bind(group, ui.colors)
            container.addView(group, FrameLayout.LayoutParams(-1, -2))
            field = dropdown
        }

        override fun unbindView(item: SettingsLanguageItem) {
            val retired = field
            field = null
            retired?.close()
            container.removeAllViews()
        }
    }
}
