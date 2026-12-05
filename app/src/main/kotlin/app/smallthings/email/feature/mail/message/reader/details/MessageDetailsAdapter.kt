package app.smallthings.email.legacy.ui.messagedetails

import android.content.res.ColorStateList
import android.content.res.Resources
import android.os.SystemClock
import android.view.MotionEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.widget.TooltipCompat
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import app.smallthings.email.android.R
import app.smallthings.email.compat.legacy.ui.folder.FolderIconProvider
import app.smallthings.email.legacy.contacts.ContactPictureLoader
import app.smallthings.email.legacy.mailstore.MessageDate
import app.smallthings.email.legacy.ui.NativeContactAvatarView
import app.smallthings.email.legacy.ui.resolveColorAttribute
import java.text.DateFormat
import org.smallthingz.ui.MailMessageDetails
import org.smallthingz.ui.MailMessageDetails.Crypto
import org.smallthingz.ui.MailMessageDetails.Group
import org.smallthingz.ui.MailMessageDetails.Kind
import org.smallthingz.ui.MailMessageDetails.Row

internal class MessageDetailsAdapter(
    private val pictures: ContactPictureLoader,
    private val folderIcons: FolderIconProvider,
    private val acceptsAction: () -> Boolean,
    private val cryptoAction: () -> Unit,
    private val contactAction: (Participant) -> Unit,
    private val overflowAction: (View, Int, Participant) -> Unit,
) : RecyclerView.Adapter<MessageDetailsAdapter.Holder>() {
    private class Publication(val details: MessageDetailsUi, appearance: MessageDetailsAppearance) : MailMessageDetails.Addresses {
        override fun size(group: Group) = details.members(group).size
        override fun participant(group: Group, index: Int): Long {
            val person = details.members(group)[index]
            return MailMessageDetails.participant(person.emailAddress, person.isInContacts, person.displayName != null)
        }
        val rows = MailMessageDetails(this, when (details.cryptoDetails?.isClickable) {
            null -> Crypto.Absent
            true -> Crypto.Action
            false -> Crypto.Status
        }, details.folder != null, appearance.showContactPicture)
    }

    private var publication: Publication? = null

    init {
        setHasStableIds(true)
        stateRestorationPolicy = StateRestorationPolicy.PREVENT_WHEN_EMPTY
    }

    fun publish(details: MessageDetailsUi, appearance: MessageDetailsAppearance) {
        publication = Publication(details, appearance)
        notifyDataSetChanged()
    }

    fun participantAt(position: Int): Participant? {
        val page = publication ?: return null
        if (position !in 0 until page.rows.size() || page.rows.kind(position) != Kind.Participant) return null
        val row = page.rows.row(position)
        return page.details.members(row.group())[row.index()]
    }

    override fun getItemCount() = publication?.rows?.size() ?: 0
    override fun getItemId(position: Int) = checkNotNull(publication).rows.id(position)
    override fun getItemViewType(position: Int) = when (checkNotNull(publication).rows.kind(position)) {
        Kind.Date -> R.layout.message_details_date_item
        Kind.Crypto -> R.layout.message_details_crypto_status_item
        Kind.Header -> R.layout.message_details_section_header_item
        Kind.Participant -> R.layout.message_details_participant_item
        Kind.Divider -> R.layout.message_details_divider_item
        Kind.Folder -> R.layout.message_details_folder_name_item
    }

    internal class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val originalBackground = view.background
        private var owner: Any? = null

        fun bindOwner(next: Any?) {
            if (owner != null && owner != next) {
                val now = SystemClock.uptimeMillis()
                val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
                fun cancelPress(control: View) {
                    control.cancelPendingInputEvents()
                    control.dispatchTouchEvent(cancel)
                    control.keyDispatcherState?.reset(control)
                    control.isPressed = false
                }
                try {
                    cancelPress(itemView)
                    if (itemView.id == R.id.participants_container) {
                        cancelPress(itemView.findViewById(R.id.menu_add_contact))
                        cancelPress(itemView.findViewById(R.id.menu_overflow))
                    }
                } finally {
                    cancel.recycle()
                }
            }
            owner = next
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(LayoutInflater.from(parent.context).inflate(viewType, parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val page = checkNotNull(publication)
        val row = page.rows.row(position)
        val view = holder.itemView
        fun onAction(action: () -> Unit) = View.OnClickListener {
            if (publication === page && holder.bindingAdapterPosition == position && view.isShown && acceptsAction()) action()
        }
        when (row.kind()) {
            Kind.Date -> (view as TextView).text = page.details.date.label(view.resources)
            Kind.Header -> {
                view.findViewById<TextView>(R.id.title).setText(row.group().title)
                view.findViewById<TextView>(R.id.extra).apply {
                    isVisible = row.index() > 1
                    text = if (isVisible) row.index().toString() else null
                }
            }
            Kind.Crypto -> {
                val crypto = checkNotNull(page.details.cryptoDetails)
                holder.bindOwner(crypto)
                val status = crypto.cryptoStatus
                val icon = view.findViewById<ImageView>(R.id.crypto_status_icon)
                icon.setImageResource(status.statusIconRes)
                icon.imageTintList = ColorStateList.valueOf(view.context.theme.resolveColorAttribute(status.colorAttr))
                view.findViewById<TextView>(R.id.crypto_status_title).text = status.titleTextRes?.let(view.resources::getString)
                view.findViewById<TextView>(R.id.crypto_status_description).text = status.descriptionTextRes?.let(view.resources::getString)
                holder.bindPrimary(row, onAction(cryptoAction))
            }
            Kind.Participant -> {
                val person = page.details.members(row.group())[row.index()]
                holder.bindOwner(person)
                view.findViewById<TextView>(R.id.name).apply {
                    text = person.displayName
                    isVisible = row.named()
                }
                view.findViewById<TextView>(R.id.email).text = person.emailAddress
                val avatar = view.findViewById<NativeContactAvatarView>(R.id.contact_picture)
                if (row.picture()) pictures.setContactPicture(avatar, person.address)
                else if (avatar.isVisible && avatar.imageView.drawable != null) avatar.setImageDrawable(null)
                avatar.isVisible = row.picture()
                val contact = onAction { contactAction(person) }
                holder.bindPrimary(row, contact)
                view.findViewById<ImageView>(R.id.menu_add_contact).apply {
                    setImageResource(if (row.known()) R.drawable.ic_person else R.drawable.ic_person_add)
                    contentDescription = context.getString(if (row.known()) R.string.action_view_contact else R.string.action_add_to_contacts)
                    TooltipCompat.setTooltipText(this, contentDescription)
                    setOnClickListener(contact)
                }
                view.findViewById<View>(R.id.menu_overflow).apply {
                    TooltipCompat.setTooltipText(this, contentDescription)
                    setOnClickListener(onAction { overflowAction(this, position, person) })
                }
            }
            Kind.Folder -> {
                val folder = checkNotNull(page.details.folder)
                view.findViewById<TextView>(R.id.folder_name).text = folder.displayName
                view.findViewById<ImageView>(R.id.folder_icon).setImageResource(folderIcons.getFolderIcon(folder.type))
            }
            Kind.Divider -> Unit
        }
    }

    private fun Holder.bindPrimary(row: Row, listener: View.OnClickListener) {
        itemView.setOnClickListener(if (row.clickable()) listener else null)
        itemView.isClickable = row.clickable()
        itemView.isFocusable = row.clickable()
        itemView.background = if (row.clickable()) originalBackground else null
    }

    override fun onViewRecycled(holder: Holder) {
        holder.bindOwner(null)
        holder.itemView.setOnClickListener(null)
        if (holder.itemViewType == R.layout.message_details_participant_item) {
            holder.itemView.findViewById<View>(R.id.menu_add_contact).setOnClickListener(null)
            holder.itemView.findViewById<View>(R.id.menu_overflow).setOnClickListener(null)
        }
    }
}

private fun MessageDetailsUi.members(group: Group) = when (group) {
    Group.From -> from
    Group.Sender -> sender
    Group.ReplyTo -> replyTo
    Group.To -> to
    Group.Cc -> cc
    Group.Bcc -> bcc
}

private val Group.title: Int get() = when (this) {
    Group.From -> R.string.message_details_from_section_title
    Group.Sender -> R.string.message_details_sender_section_title
    Group.ReplyTo -> R.string.message_details_replyto_section_title
    Group.To -> R.string.message_details_to_section_title
    Group.Cc -> R.string.message_details_cc_section_title
    Group.Bcc -> R.string.message_details_bcc_section_title
}

internal fun MessageDate.label(resources: Resources): String = when (this) {
    is MessageDate.ValidDate -> DateFormat.getDateTimeInstance(
        DateFormat.LONG, DateFormat.MEDIUM, resources.configuration.locales[0],
    ).format(date)
    is MessageDate.InvalidDate -> dateHeader
    MessageDate.MissingDate -> resources.getString(R.string.message_details_missing_date)
}
