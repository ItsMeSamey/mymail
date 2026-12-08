package app.smallthings.email.legacy.ui.messagelist.item

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView.ViewHolder
import app.smallthings.email.android.R
import app.smallthings.email.core.ui.nativeui.NativeXmlTextView

class FooterViewHolder(view: View) : ViewHolder(view) {
    val textView: NativeXmlTextView = view.findViewById(R.id.main_text)

    fun bind(listItem: String?) {
        textView.text = listItem
    }

    companion object {
        fun create(
            layoutInflater: LayoutInflater,
            parent: ViewGroup,
            onClickListener: View.OnClickListener,
        ): FooterViewHolder {
            val view = layoutInflater.inflate(R.layout.message_list_item_footer, parent, false)
            view.setOnClickListener(onClickListener)
            return FooterViewHolder(view)
        }
    }
}
