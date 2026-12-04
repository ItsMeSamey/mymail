package app.smallthings.email.legacy.ui.settings

import android.view.View
import android.view.ViewGroup
import androidx.annotation.DrawableRes
import app.smallthings.email.android.R
import com.mikepenz.fastadapter.FastAdapter
import com.mikepenz.fastadapter.items.AbstractItem

@Suppress("detekt.UnnecessaryAnnotationUseSiteTarget") // https://github.com/detekt/detekt/issues/8212
internal class SettingsCallbackItem(
    override var identifier: Long,
    val text: String,
    @param:DrawableRes val icon: Int,
    val action: () -> Unit,
) : AbstractItem<SettingsCallbackItem.ViewHolder>(), NativeSettingsPanelItem {
    override var panelFirst = true
    override var panelLast = true
    override val type = R.id.settings_list_callback_item

    override val layoutRes = R.layout.text_icon_list_item

    override fun getViewHolder(v: View) = ViewHolder(v)

    class ViewHolder(view: View) : FastAdapter.ViewHolder<SettingsCallbackItem>(view) {
        private val row = createNativeSettingsActionRow(view as ViewGroup)

        override fun bindView(item: SettingsCallbackItem, payloads: List<Any>) {
            bindNativeSettingsPanel(itemView, item, item.panelFirst, item.panelLast)
            row.bind(item.text, null, row.context.getDrawable(item.icon)) { itemView.performClick() }
        }

        override fun unbindView(item: SettingsCallbackItem) {
            row.unbindSettingsItem()
        }
    }
}
