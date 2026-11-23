package app.smallthings.email.legacy.ui.settings

import android.view.View
import android.view.ViewGroup
import androidx.annotation.DrawableRes
import androidx.annotation.IdRes
import app.smallthings.email.legacy.ui.R
import com.mikepenz.fastadapter.FastAdapter
import com.mikepenz.fastadapter.items.AbstractItem

@Suppress("detekt.UnnecessaryAnnotationUseSiteTarget") // https://github.com/detekt/detekt/issues/8212
internal class SettingsActionItem(
    override var identifier: Long,
    val text: String,
    @param:IdRes val navigationAction: Int,
    @param:DrawableRes val icon: Int,
) : AbstractItem<SettingsActionItem.ViewHolder>(), NativeSettingsPanelItem {
    override var panelFirst = true
    override var panelLast = true
    override val type = R.id.settings_list_action_item

    override val layoutRes = R.layout.text_icon_list_item

    override fun getViewHolder(v: View) = ViewHolder(v)

    class ViewHolder(view: View) : FastAdapter.ViewHolder<SettingsActionItem>(view) {
        private val row = createNativeSettingsActionRow(view as ViewGroup)

        override fun bindView(item: SettingsActionItem, payloads: List<Any>) {
            bindNativeSettingsPanel(itemView, item.panelFirst, item.panelLast)
            row.bind(title = item.text, icon = row.context.getDrawable(item.icon)) { itemView.performClick() }
        }

        override fun unbindView(item: SettingsActionItem) {
            row.bind(title = "")
        }
    }
}
