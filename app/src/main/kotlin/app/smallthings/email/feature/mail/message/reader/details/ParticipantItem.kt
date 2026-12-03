package app.smallthings.email.legacy.ui.messagedetails

import android.view.View
import app.smallthings.email.legacy.ui.NativeContactAvatarView
import androidx.appcompat.widget.TooltipCompat
import androidx.core.view.isVisible
import app.smallthings.email.legacy.contacts.ContactPictureLoader
import app.smallthings.email.android.R
import android.widget.TextView
import com.mikepenz.fastadapter.FastAdapter
import com.mikepenz.fastadapter.items.AbstractItem

internal class ParticipantItem(
    private val contactPictureLoader: ContactPictureLoader,
    private val showContactsPicture: Boolean,
    val participant: Participant,
) : AbstractItem<ParticipantItem.ViewHolder>() {
    override val type: Int = R.id.message_details_participant
    override val layoutRes = R.layout.message_details_participant_item

    override fun getViewHolder(v: View) = ViewHolder(v)

    class ViewHolder(view: View) : FastAdapter.ViewHolder<ParticipantItem>(view) {
        val menuAddContact: android.widget.ImageView = view.findViewById(R.id.menu_add_contact)
        val menuOverflow: View = view.findViewById(R.id.menu_overflow)

        private val contactPicture: NativeContactAvatarView = view.findViewById(R.id.contact_picture)
        private val name = view.findViewById<TextView>(R.id.name)
        private val email = view.findViewById<TextView>(R.id.email)
        private val originalBackground = view.background

        init {
            TooltipCompat.setTooltipText(menuAddContact, menuAddContact.contentDescription)
            TooltipCompat.setTooltipText(menuOverflow, menuOverflow.contentDescription)
        }

        override fun bindView(item: ParticipantItem, payloads: List<Any>) {
            val participant = item.participant

            if (participant.displayName != null) {
                name.text = participant.displayName
                name.isVisible = true
            } else {
                name.isVisible = false
            }
            email.text = participant.emailAddress

            val known = participant.contactLookupUri != null
            menuAddContact.setImageResource(if (known) R.drawable.ic_person else R.drawable.ic_person_add)
            menuAddContact.contentDescription = itemView.context.getString(
                if (known) R.string.action_view_contact else R.string.action_add_to_contacts,
            )
            TooltipCompat.setTooltipText(menuAddContact, menuAddContact.contentDescription)

            if (item.showContactsPicture) {
                contactPicture.isVisible = true
                item.contactPictureLoader.setContactPicture(contactPicture, participant.address)
            } else {
                contactPicture.isVisible = false
            }

            if (item.participant.isInContacts) {
                itemView.isClickable = true
                itemView.background = originalBackground
            } else {
                itemView.isClickable = false
                itemView.background = null
            }
        }

        override fun unbindView(item: ParticipantItem) {
            name.text = null
            email.text = null
        }
    }
}
