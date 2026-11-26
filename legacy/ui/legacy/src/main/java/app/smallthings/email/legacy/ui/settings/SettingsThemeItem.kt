package app.smallthings.email.legacy.ui.settings

import android.view.View
import android.widget.FrameLayout
import app.smallthings.email.core.preference.display.coreSettings.DisplayCoreSettingsPreferenceManager
import app.smallthings.email.core.ui.theme.api.ReverbDropdownOwner
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.ui.settings.general.ApplicationThemeView
import com.mikepenz.fastadapter.FastAdapter
import com.mikepenz.fastadapter.items.AbstractItem
import smallthingz.ui.components.NativeThemeMode

internal class SettingsThemeItem(
    private val settings: DisplayCoreSettingsPreferenceManager,
    private val dropdowns: ReverbDropdownOwner,
    private val onSelection: (NativeThemeMode) -> Boolean,
) : AbstractItem<SettingsThemeItem.ViewHolder>() {
    // Static home rows use positive IDs and account rows have the account UUID's hash space.
    override var identifier = Long.MIN_VALUE
    override val type = R.id.settings_list_theme_item
    override val layoutRes = R.layout.preference_application_theme
    override var isSelectable = false

    override fun getViewHolder(v: View) = ViewHolder(v, settings)

    class ViewHolder(view: View, settings: DisplayCoreSettingsPreferenceManager) :
        FastAdapter.ViewHolder<SettingsThemeItem>(view) {
        private val control = ApplicationThemeView(view.context, settings)

        init {
            view.findViewById<FrameLayout>(R.id.application_theme_selector).addView(
                control,
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT),
            )
        }

        override fun bindView(item: SettingsThemeItem, payloads: List<Any>) {
            control.bindOwner(enabled = true, owner = item.dropdowns, onSelection = item.onSelection)
        }

        override fun unbindView(item: SettingsThemeItem) {
            control.bindOwner(enabled = false, owner = null) { false }
        }
    }
}
