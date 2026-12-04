package app.smallthings.email.legacy.ui.settings

import org.smallthingz.ui.NativeSettingsLabel
import android.view.View
import app.smallthings.email.android.R
import com.mikepenz.fastadapter.FastAdapter
import com.mikepenz.fastadapter.items.AbstractItem

internal class SettingsDividerItem(
    override var identifier: Long,
    val text: String,
) : AbstractItem<SettingsDividerItem.ViewHolder>() {
    override val type = R.id.settings_list_header_item

    override val layoutRes = R.layout.text_divider_list_item

    override fun getViewHolder(v: View) = ViewHolder(createReverbSettingsSectionTitle(v))

    class ViewHolder(view: View) : FastAdapter.ViewHolder<SettingsDividerItem>(view) {
        val text: NativeSettingsLabel = view.findViewById(R.id.text)

        override fun bindView(item: SettingsDividerItem, payloads: List<Any>) {
            text.setLabel(item.text)
        }

        override fun unbindView(item: SettingsDividerItem) {
            text.setLabel("")
        }
    }
}
