package app.smallthings.email.legacy.activity

import android.content.Context
import android.graphics.Typeface
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.widget.TooltipCompat
import app.smallthings.email.android.R
import app.smallthings.email.legacy.activity.compose.RecipientAdapter
import app.smallthings.email.legacy.ui.ContactBadge
import app.smallthings.email.legacy.view.RecipientSelectView.Recipient

open class AlternateRecipientAdapter(
    private val context: Context,
    private val listener: AlternateRecipientListener,
) : BaseAdapter() {
    interface AlternateRecipientListener {
        fun onRecipientRemove(currentRecipient: Recipient)
        fun onRecipientChange(currentRecipient: Recipient, alternateRecipient: Recipient)
        fun onRecipientAddressCopy(currentRecipient: Recipient)
    }

    private var owner: Recipient? = null
    private var display: Recipient? = null
    private var options = emptyList<Recipient>()
    private var skip = -1
    private var revision = 0L

    open fun clear() {
        revision++
        owner = null
        display = null
        options = emptyList()
        skip = -1
    }

    open fun setCurrentRecipient(token: Recipient) {
        clear()
        owner = token
        display = token
    }

    open fun setAlternateRecipientInfo(rows: List<Recipient>?) {
        revision++
        options = rows.orEmpty()
        skip = owner?.let(options::indexOf) ?: -1
        // A refreshed provider row supplies display metadata. Only the original token owns edits.
        display = options.getOrNull(skip) ?: owner
        notifyDataSetChanged()
    }

    override fun getCount(): Int = if (display == null) 0 else 2 + options.size - if (skip < 0) 0 else 1

    override fun getItem(position: Int): Recipient? {
        if (position < 2) return display
        val index = position - 2
        return options[if (skip >= 0 && index >= skip) index + 1 else index]
    }

    override fun getItemId(position: Int) = position.toLong()
    override fun isEnabled(position: Int) = position != 0

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val view = convertView ?: LayoutInflater.from(context).inflate(R.layout.recipient_alternate_item, parent, false)
            .apply { tag = Holder(this) }
        val holder = view.tag as Holder
        val row = checkNotNull(getItem(position))
        val token = checkNotNull(owner)
        val bound = revision
        holder.header.visibility = if (position == 0) View.VISIBLE else View.GONE
        holder.item.visibility = if (position == 0) View.GONE else View.VISIBLE
        if (position == 0) {
            holder.headerName.text = row.getNameOrUnknown(context)
            holder.headerLabel.bindLabel(row.addressLabel)
            RecipientAdapter.setContactPhotoOrPlaceholder(context, holder.headerPhoto, row)
            holder.headerPhoto.assignContactUri(row.contactLookupUri)
            holder.headerRemove.setOnClickListener {
                if (revision == bound) listener.onRecipientRemove(token)
            }
        } else {
            holder.address.text = row.address.address
            holder.addressLabel.bindLabel(row.addressLabel)
            val weight = if (position == 1) Typeface.BOLD else Typeface.NORMAL
            holder.address.setTypeface(null, weight)
            holder.addressLabel.setTypeface(null, weight)
            holder.item.setOnClickListener {
                if (revision == bound) listener.onRecipientChange(token, row)
            }
            holder.copy.setOnClickListener {
                if (revision == bound) listener.onRecipientAddressCopy(row)
            }
            RecipientAdapter.bindAvailability(holder.cryptoStatus, row)
        }
        return view
    }

    private fun TextView.bindLabel(value: String?) {
        text = value
        visibility = if (value.isNullOrEmpty()) View.GONE else View.VISIBLE
    }

    private class Holder(view: View) {
        val header: View = view.findViewById(R.id.alternate_container_header)
        val item: View = view.findViewById(R.id.alternate_container_item)
        val headerName: TextView = view.findViewById(R.id.alternate_header_name)
        val headerLabel: TextView = view.findViewById(R.id.alternate_header_label)
        val headerPhoto: ContactBadge = view.findViewById(R.id.alternate_contact_photo)
        val headerRemove: View = view.findViewById(R.id.alternate_remove)
        val copy: View = view.findViewById(R.id.button_copy_email_address)
        val address: TextView = view.findViewById(R.id.alternate_address)
        val addressLabel: TextView = view.findViewById(R.id.alternate_address_label)
        val cryptoStatus: ImageView = view.findViewById(R.id.alternate_crypto_status)

        init {
            TooltipCompat.setTooltipText(copy, copy.context.getString(R.string.copy_action))
        }
    }
}
