package app.smallthings.email.legacy.view

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.Configuration
import android.text.TextUtils
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewStub
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import app.smallthings.email.android.R
import app.smallthings.email.compat.legacy.di.DI
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.preference.display.visualSettings.message.list.DisplayMessageListSettings
import app.smallthings.email.core.preference.display.visualSettings.message.list.MessageListDateTimeFormat
import app.smallthings.email.core.preference.display.visualSettings.message.list.MessageListPreferencesManager
import app.smallthings.email.feature.mail.message.reader.api.domain.ReplyAction
import app.smallthings.email.feature.mail.message.reader.api.domain.ReplyActions
import app.smallthings.email.feature.mail.message.reader.api.strategy.ReplyActionStrategy
import app.smallthings.email.legacy.FontSizes
import app.smallthings.email.legacy.LegacyMail
import app.smallthings.email.legacy.contacts.ContactPictureLoader
import app.smallthings.email.legacy.helper.MessageHelper
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.ui.NativeContactAvatarView
import app.smallthings.email.legacy.ui.helper.RelativeDateTimeFormatter
import app.smallthings.email.legacy.ui.messageview.DisplayRecipients
import app.smallthings.email.legacy.ui.messageview.DisplayRecipientsExtractor
import app.smallthings.email.legacy.ui.messageview.MessageHeaderClickListener
import app.smallthings.email.legacy.ui.messageview.MessageViewRecipientFormatter
import app.smallthings.email.legacy.ui.messageview.ReaderHeaderNames
import app.smallthings.email.legacy.ui.messageview.RecipientNamesView
import app.smallthings.email.legacy.ui.resolveColorAttribute
import java.util.function.BooleanSupplier
import java.util.function.Supplier

open class MessageHeader(context: Context, attrs: AttributeSet?) :
    LinearLayout(context, attrs), View.OnClickListener, View.OnLongClickListener {
    private val recipientFormatter = DI.get<MessageViewRecipientFormatter>()
    private val messageListPreferencesManager = DI.get<MessageListPreferencesManager>()
    private val replyActionStrategy = DI.get<ReplyActionStrategy<LegacyAccount, Message>>()
    private val messageHelper = DI.get<MessageHelper>()
    private val fontSizes = LegacyMail.fontSizes
    private val relativeDateTimeFormatter = if (isInEditMode) null else DI.get<RelativeDateTimeFormatter>()

    private lateinit var subjectView: TextView
    private lateinit var contactPictureView: NativeContactAvatarView
    private lateinit var fromView: TextView
    private lateinit var fromAddressView: TextView
    private lateinit var cryptoStatusIcon: ImageView
    private lateinit var recipientNamesView: RecipientNamesView
    private lateinit var dateView: TextView
    private lateinit var participants: NativeReaderParticipantsLayout
    private var accountNameView: NativeReaderAccountBadge? = null
    private var attachmentSummaryContainer: ViewGroup? = null
    private lateinit var attachmentSummaryText: TextView
    private lateinit var viewAllAttachmentsButton: TextView
    private var reverbChrome: MessageHeaderChrome? = null

    private var messageHeaderClickListener: MessageHeaderClickListener? = null
    private var userActionsAllowed = BooleanSupplier { true }
    private var actionGestureOwner: Supplier<BooleanSupplier>? = null
    private var pendingGesture: BooleanSupplier? = null
    private var replyActions: ReplyActions? = null
    private var senderHeading: ReaderSenderHeading? = null
    private var senderInToolbar = false
    private var boundSender: Address? = null
    private var showSenderAvatar = false
    private var senderPhotoSelected = false
    private var boundRecipientNames: DisplayRecipients? = null

    override fun onFinishInflate() {
        super.onFinishInflate()
        subjectView = findViewById(R.id.subject)
        contactPictureView = findViewById(R.id.contact_picture)
        fromView = findViewById(R.id.from)
        fromAddressView = findViewById(R.id.reader_sender_address)
        cryptoStatusIcon = findViewById(R.id.crypto_status_icon)
        recipientNamesView = findViewById(R.id.recipients)
        dateView = findViewById(R.id.date)
        participants = findViewById(R.id.participants_container)

        fontSizes.setViewTextSize(subjectView, fontSizes.messageViewSubject)
        fontSizes.setViewTextSize(dateView, fontSizes.messageViewDate)
        fontSizes.setViewTextSize(fromView, fontSizes.messageViewSender)
        val size = fontSizes.messageViewRecipients
        if (size != FontSizes.FONT_DEFAULT) recipientNamesView.setTextSize(size)

        subjectView.setOnClickListener(this)
        subjectView.setOnLongClickListener(this)
        participants.setOnClickListener(this)
        reverbChrome = MessageHeaderChrome(this, fontSizes)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        reverbChrome?.bind()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        reverbChrome?.bind()
        if (::contactPictureView.isInitialized) bindSenderAvatar()
    }

    override fun onDetachedFromWindow() {
        pendingGesture = null
        super.onDetachedFromWindow()
    }

    override fun onClick(view: View) {
        if (!userActionsAllowed.asBoolean) return
        when (view.id) {
            R.id.subject -> subjectView.maxLines =
                if (subjectView.maxLines == DEFAULT_SUBJECT_LINES) Int.MAX_VALUE else DEFAULT_SUBJECT_LINES
            R.id.participants_container -> messageHeaderClickListener?.onParticipantsContainerClick()
            R.id.view_all_attachments, R.id.attachment_summary_container ->
                messageHeaderClickListener?.onViewAllAttachmentsClick()
        }
    }

    override fun onLongClick(view: View): Boolean {
        if (!userActionsAllowed.asBoolean) return false
        if (view.id == R.id.subject) {
            val clip = ClipData.newPlainText("subject", subjectView.text.toString())
            DI.get<ClipboardManager>().setPrimaryClip(clip)
            Toast.makeText(context, createMessageForSubject(), Toast.LENGTH_LONG).show()
        }
        return true
    }

    open fun createMessageForSubject(): String = resources.getString(R.string.copy_subject_to_clipboard)

    open fun setActionGestureOwner(actionGestureOwner: Supplier<BooleanSupplier>?) {
        this.actionGestureOwner = actionGestureOwner
    }

    open fun setUserActionsAllowed(userActionsAllowed: BooleanSupplier) {
        this.userActionsAllowed = userActionsAllowed
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> pendingGesture = actionGestureOwner?.get()
            MotionEvent.ACTION_CANCEL -> pendingGesture = null
            MotionEvent.ACTION_UP -> {
                val owner = pendingGesture
                pendingGesture = null
                if (owner?.asBoolean == false) {
                    val cancel = MotionEvent.obtain(event)
                    try {
                        cancel.action = MotionEvent.ACTION_CANCEL
                        return super.dispatchTouchEvent(cancel)
                    } finally {
                        cancel.recycle()
                    }
                }
            }
        }
        return super.dispatchTouchEvent(event)
    }

    open fun bindAccountIndicator(account: LegacyAccount, showAccountIndicator: Boolean) {
        if (!showAccountIndicator) {
            accountNameView?.visibility = GONE
            return
        }
        val badge = accountNameView ?: (findViewById<ViewStub>(R.id.reader_account_badge_stub).inflate()
            as NativeReaderAccountBadge).also {
            accountNameView = it
            fontSizes.setViewTextSize(it, fontSizes.messageViewAccountName)
            reverbChrome?.bindAccountBadge(it)
        }
        badge.visibility = VISIBLE
        badge.text = account.profile.name
        badge.setAccountColor(account.profile.color)
    }

    /** Bind message data immediately. The reader owns scheduling and admitting the later contact lookup. */
    @Suppress("EXPOSED_FUNCTION_RETURN_TYPE") // Preserve the Java API for the internal lookup result.
    open fun populate(
        message: Message?,
        account: LegacyAccount?,
        showStar: Boolean,
        showAccountIndicator: Boolean,
    ): Supplier<ReaderHeaderNames>? = populate(message, account, showStar, showAccountIndicator, selected = true)

    @Suppress("EXPOSED_FUNCTION_RETURN_TYPE", "UNUSED_PARAMETER")
    open fun populate(
        message: Message?,
        account: LegacyAccount?,
        showStar: Boolean,
        showAccountIndicator: Boolean,
        selected: Boolean,
    ): Supplier<ReaderHeaderNames>? {
        if (message == null || account == null) {
            replyActions = null
            boundSender = null
            showSenderAvatar = false
            bindSenderAvatar()
            bindSenderText("")
            clearRecipientNames()
            accountNameView?.visibility = GONE
            dateView.visibility = GONE
            return null
        }
        senderPhotoSelected = selected
        bindAccountIndicator(account, showAccountIndicator)
        val settings = messageListPreferencesManager.getConfig()
        val sender = message.from.firstOrNull()
        boundSender = sender
        showSenderAvatar = settings.isShowContactPicture
        bindSenderAvatar()

        val extractor = DisplayRecipientsExtractor(recipientFormatter, recipientNamesView.maxNumberOfRecipientNames)
        val recipients = extractor.selectDisplayRecipients(message, account)
        bindNames(
            ReaderHeaderNames(
                messageHelper.getSenderDisplayName(sender, lookupContact = false),
                extractor.format(recipients, account, lookupContacts = false),
            ),
        )
        val sent = message.sentDate
        dateView.visibility = if (sent != null) VISIBLE else GONE
        if (sent != null) dateView.text = relativeDateTimeFormatter?.formatDate(sent.time, MessageListDateTimeFormat.Contextual)
        replyActions = replyActionStrategy.getReplyActions(account, message)
        visibility = VISIBLE
        if (!settings.allowsContactNames()) return null

        // Capture this binding's inputs, since the view may be recycled before the lookup runs.
        val helper = messageHelper
        return Supplier {
            ReaderHeaderNames(helper.getSenderDisplayName(sender), extractor.format(recipients, account, lookupContacts = true))
        }
    }

    open fun allowsContactNames(): Boolean = messageListPreferencesManager.getConfig().allowsContactNames()

    private fun DisplayMessageListSettings.allowsContactNames() = isShowContactName && isShowCorrespondentNames

    @Suppress("EXPOSED_PARAMETER_TYPE") // Companion to the public populate overloads.
    open fun bindNames(names: ReaderHeaderNames) {
        bindSenderText(names.sender)
        val recipients = names.recipients
        if (recipients != boundRecipientNames) {
            recipientNamesView.setRecipients(recipients.recipientNames, recipients.numberOfRecipients)
            boundRecipientNames = recipients
        }
    }

    open fun clearRecipientNames() {
        if (boundRecipientNames == null) return
        boundRecipientNames = null
        recipientNamesView.setRecipients(emptyList(), 0)
    }

    open fun setSenderInToolbar(enabled: Boolean) {
        if (senderInToolbar == enabled) return
        senderInToolbar = enabled
        participants.setFullscreenMetadata(enabled)
        fromView.visibility = if (enabled) GONE else VISIBLE
        fromAddressView.visibility = if (fromAddressView.text.isNotEmpty()) VISIBLE else GONE
        participants.isClickable = !enabled
        participants.isFocusable = !enabled
        bindSenderAvatar()
    }

    open fun senderHeading(): View = senderHeading ?: ReaderSenderHeading(context) {
        messageHeaderClickListener?.onParticipantsContainerClick()
    }.also {
        senderHeading = it
        it.bindSender(fromView.text, fromAddressView.text)
        bindSenderAvatar()
    }

    open fun readerReplyActions(): List<ReplyAction> {
        val actions = replyActions ?: return emptyList()
        return listOfNotNull(actions.defaultAction) + actions.additionalActions
    }

    open fun bindIndexedSender(address: Address?, indexedName: CharSequence?, selected: Boolean, fullscreen: Boolean) {
        boundSender = address
        showSenderAvatar = messageListPreferencesManager.getConfig().isShowContactPicture
        senderPhotoSelected = selected
        if (senderInToolbar == fullscreen) bindSenderAvatar() else setSenderInToolbar(fullscreen)
        bindSenderText(indexedName ?: messageHelper.getSenderDisplayName(address, lookupContact = false))
    }

    private fun bindSenderText(sender: CharSequence) {
        val mailbox = boundSender?.address.orEmpty()
        val title = if (mailbox.isNotEmpty() && (sender.isEmpty() || mailbox.equals(sender.toString().trim(), ignoreCase = true))) {
            resources.getText(R.string.message_details_from_section_title)
        } else sender
        fromAddressView.text = mailbox
        fromAddressView.visibility = if (mailbox.isNotEmpty()) VISIBLE else GONE
        if (!TextUtils.equals(fromView.text, title)) fromView.text = title
        senderHeading?.bindSender(title, mailbox)
    }

    open fun setSenderPhotoSelected(selected: Boolean) {
        if (senderPhotoSelected == selected) return
        senderPhotoSelected = selected
        bindSenderAvatar()
    }

    private fun bindSenderAvatar() {
        contactPictureView.visibility = if (!senderInToolbar && showSenderAvatar) VISIBLE else GONE
        val heading = senderHeading
        heading?.showAvatar(senderInToolbar && showSenderAvatar)
        val target = if (senderInToolbar) heading?.avatar else contactPictureView
        if (target !== contactPictureView || !showSenderAvatar) contactPictureView.setImageDrawable(null)
        if (heading != null && (target !== heading.avatar || !showSenderAvatar)) heading.avatar.setImageDrawable(null)
        if (!showSenderAvatar || target == null) return
        val sender = boundSender
        if (sender == null) {
            target.setImageResource(R.drawable.ic_account_circle)
            return
        }
        val loader = DI.get<ContactPictureLoader>()
        if (senderPhotoSelected) loader.setReaderContactPicture(target, sender) else loader.setReaderMonogram(target, sender)
    }

    open fun setSubject(subject: String) {
        if (!TextUtils.equals(subjectView.text, subject)) subjectView.text = subject
    }

    open fun hideCryptoStatus() {
        cryptoStatusIcon.visibility = GONE
    }

    open fun setCryptoStatusLoading() = setCryptoStatus(MessageCryptoDisplayStatus.LOADING)

    open fun setCryptoStatusDisabled() = setCryptoStatus(MessageCryptoDisplayStatus.DISABLED)

    open fun setCryptoStatus(displayStatus: MessageCryptoDisplayStatus) {
        cryptoStatusIcon.isEnabled = displayStatus.isEnabled
        cryptoStatusIcon.visibility = VISIBLE
        cryptoStatusIcon.setImageResource(displayStatus.statusIconRes)
        cryptoStatusIcon.setColorFilter(context.theme.resolveColorAttribute(displayStatus.colorAttr))
    }

    open fun setMessageHeaderClickListener(messageHeaderClickListener: MessageHeaderClickListener?) {
        this.messageHeaderClickListener = messageHeaderClickListener
    }

    open fun setAttachmentSummary(summaryText: String, viewButtonText: String) {
        val container = attachmentSummaryContainer ?: (findViewById<ViewStub>(R.id.reader_attachment_summary_stub).inflate()
            as ViewGroup).also {
            attachmentSummaryContainer = it
            it.setOnClickListener(this)
            attachmentSummaryText = it.findViewById(R.id.attachment_summary_text)
            viewAllAttachmentsButton = it.findViewById(R.id.view_all_attachments)
            viewAllAttachmentsButton.setOnClickListener(this)
            reverbChrome?.bindAttachmentSummary(it)
        }
        attachmentSummaryText.text = summaryText
        viewAllAttachmentsButton.text = viewButtonText
        container.visibility = VISIBLE
    }

    open fun hideAttachmentSummary() {
        attachmentSummaryContainer?.visibility = GONE
    }

    private companion object {
        const val DEFAULT_SUBJECT_LINES = 3
    }
}
