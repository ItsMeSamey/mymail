package app.smallthings.email.legacy.activity.compose

import android.content.Context
import android.text.Spannable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Filter
import android.widget.Filterable
import android.widget.ImageView
import android.widget.TextView
import app.smallthings.email.android.R
import app.smallthings.email.compat.legacy.di.DI
import app.smallthings.email.legacy.contacts.ContactPictureLoader
import app.smallthings.email.legacy.ui.NativeContactAvatarView
import app.smallthings.email.legacy.ui.compose.NativeRecipientDropdownRow
import app.smallthings.email.legacy.view.RecipientSelectView.Recipient
import app.smallthings.email.legacy.view.RecipientSelectView.RecipientCryptoStatus
import java.util.regex.Pattern

open class RecipientAdapter(private val context: Context) : BaseAdapter(), Filterable {
    @Volatile private var recipients: List<Recipient>? = null
    private var highlightPattern: Pattern? = null

    open fun setRecipients(recipients: List<Recipient>?) {
        this.recipients = recipients
        notifyDataSetChanged()
    }

    open fun setHighlight(highlight: String?) {
        if (highlightPattern?.pattern() == highlight) return
        highlightPattern = if (highlight.isNullOrEmpty()) null else {
            Pattern.compile(highlight, Pattern.LITERAL or Pattern.CASE_INSENSITIVE)
        }
    }

    override fun getCount() = recipients?.size ?: 0
    override fun getItem(position: Int): Recipient? = recipients?.get(position)
    override fun getItemId(position: Int) = position.toLong()

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val row = (convertView ?: LayoutInflater.from(context).inflate(R.layout.recipient_dropdown_item, parent, false)
            .apply { tag = Holder(this) }) as NativeRecipientDropdownRow
        val holder = row.tag as Holder
        val recipient = checkNotNull(getItem(position))
        holder.name.text = row.highlight(recipient.getDisplayNameOrUnknown(context))
        holder.email.text = row.highlight(recipient.address.address)
        setContactPhotoOrPlaceholder(context, holder.photo, recipient)
        bindAvailability(holder.cryptoStatus, recipient)
        return row
    }

    private fun NativeRecipientDropdownRow.highlight(text: String): CharSequence {
        val matcher = highlightPattern?.matcher(text) ?: return text
        if (!matcher.find()) return text
        val highlighted = Spannable.Factory.getInstance().newSpannable(text)
        do {
            highlighted.setSpan(createHighlightSpan(), matcher.start(), matcher.end(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        } while (matcher.find())
        return highlighted
    }

    // RecipientSelectView owns the lookup. A late Filter callback must never replace newer results.
    private val resultFilter = object : Filter() {
        override fun performFiltering(constraint: CharSequence?): FilterResults? {
            val rows = recipients ?: return null
            return FilterResults().apply {
                values = rows
                count = rows.size
            }
        }

        override fun publishResults(constraint: CharSequence?, results: FilterResults?) {
            notifyDataSetChanged()
        }
    }

    override fun getFilter(): Filter = resultFilter

    private class Holder(view: View) {
        val name: TextView = view.findViewById(R.id.text1)
        val email: TextView = view.findViewById(R.id.text2)
        val photo: NativeContactAvatarView = view.findViewById(R.id.contact_photo)
        val cryptoStatus: ImageView = view.findViewById(R.id.contact_crypto_status_icon)
    }

    companion object {
        @JvmStatic
        fun bindAvailability(badge: View, recipient: Recipient) {
            badge.visibility = when (recipient.cryptoStatus) {
                RecipientCryptoStatus.AVAILABLE_TRUSTED, RecipientCryptoStatus.AVAILABLE_UNTRUSTED -> View.VISIBLE
                else -> View.GONE
            }
        }

        @JvmStatic
        @Suppress("UNUSED_PARAMETER")
        fun setContactPhotoOrPlaceholder(context: Context, avatar: NativeContactAvatarView, recipient: Recipient) {
            DI.get<ContactPictureLoader>().setContactPicture(avatar, recipient)
        }

        @JvmStatic
        @Suppress("UNUSED_PARAMETER")
        fun setContactPhotoOrPlaceholder(context: Context, imageView: ImageView, recipient: Recipient) {
            DI.get<ContactPictureLoader>().setContactPicture(imageView, recipient)
        }
    }
}
