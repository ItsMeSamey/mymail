package app.smallthings.email.legacy.ui.messagedetails

import android.view.View
import app.smallthings.email.android.R
import android.widget.TextView
import app.smallthings.email.legacy.mailstore.MessageDate
import java.text.DateFormat
import com.mikepenz.fastadapter.FastAdapter
import com.mikepenz.fastadapter.items.AbstractItem

internal class MessageDateItem(private val date: MessageDate) : AbstractItem<MessageDateItem.ViewHolder>() {
    override val type: Int = R.id.message_details_date
    override val layoutRes = R.layout.message_details_date_item

    override fun getViewHolder(v: View) = ViewHolder(v)

    class ViewHolder(view: View) : FastAdapter.ViewHolder<MessageDateItem>(view) {
        private val textView = view.findViewById<TextView>(R.id.date)

        override fun bindView(item: MessageDateItem, payloads: List<Any>) {
            textView.text = when (val date = item.date) {
                is MessageDate.ValidDate -> DateFormat.getDateTimeInstance(
                    DateFormat.LONG, DateFormat.MEDIUM, textView.resources.configuration.locales[0],
                ).format(date.date)
                is MessageDate.InvalidDate -> date.dateHeader
                MessageDate.MissingDate -> textView.resources.getString(R.string.message_details_missing_date)
            }
        }

        override fun unbindView(item: MessageDateItem) {
            textView.text = null
        }
    }
}
