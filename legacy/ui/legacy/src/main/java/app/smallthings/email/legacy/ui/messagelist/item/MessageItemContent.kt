package app.smallthings.email.legacy.ui.messagelist.item

import android.content.Context
import android.text.Spanned
import android.text.SpannedString
import android.view.View
import app.smallthings.email.legacy.FontSizes
import app.smallthings.email.legacy.helper.Utility
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.contacts.ContactPictureLoader
import app.smallthings.email.legacy.ui.messagelist.MessageListAppearance
import app.smallthings.email.legacy.ui.messagelist.MessageListItem
import kotlin.time.ExperimentalTime
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toPersistentList
import app.smallthings.email.feature.mail.message.list.preferences.MessageListPreferences
import app.smallthings.email.feature.mail.message.list.R as MessageListR
import app.smallthings.email.feature.mail.message.list.preferences.MessageListTypography
import app.smallthings.email.feature.mail.message.list.ui.component.config.MessageItemAccountIndicator
import app.smallthings.email.feature.mail.message.list.ui.component.organism.ReadMessageItem
import app.smallthings.email.feature.mail.message.list.ui.component.organism.UnreadMessageItem
import app.smallthings.email.feature.mail.message.list.ui.state.Account
import app.smallthings.email.feature.mail.message.list.ui.state.Avatar
import app.smallthings.email.feature.mail.message.list.ui.state.ComposedAddressStyle
import app.smallthings.email.feature.mail.message.list.ui.state.ComposedAddressUi
import app.smallthings.email.feature.mail.message.list.ui.state.MessageItemUi

/** Creates the native message row while preserving the legacy mail model bridge. */
@Suppress("LongParameterList")
@OptIn(ExperimentalTime::class)
internal fun MessageItemContent(
    context: Context,
    item: MessageListItem,
    isActive: Boolean,
    isSelected: Boolean,
    contactsPictureLoader: ContactPictureLoader,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onAvatarClick: () -> Unit,
    onFavouriteClick: (Boolean) -> Unit,
    appearance: MessageListAppearance,
): View {
    val avatar = when {
        !appearance.showContactPicture -> null
        item.displayAddress == null -> Avatar.Icon(MessageListR.drawable.message_list_check)
        else -> Avatar.ImageRequest(contactsPictureLoader.contactImageModel(item.displayAddress))
    }
    val state = item.toMessageItemUi(context, appearance, isSelected, isActive, avatar)
    val preferences = MessageListPreferences(
        density = appearance.density,
        groupConversations = appearance.showingThreadedList,
        showCorrespondentNames = false,
        showMessageAvatar = appearance.showContactPicture,
        showFavouriteButton = appearance.stars,
        senderAboveSubject = appearance.senderAboveSubject,
        excerptLines = appearance.previewLines,
        dateTimeFormat = appearance.dateTimeFormat,
        colorizeBackgroundWhenRead = appearance.backGroundAsReadIndicator,
        typography = MessageListTypography(
            senderSizeSp = appearance.fontSizes.messageListSender.messageListSizeSp(),
            subjectSizeSp = appearance.fontSizes.messageListSubject.messageListSizeSp(),
            previewSizeSp = appearance.fontSizes.messageListPreview.messageListSizeSp(),
            dateSizeSp = appearance.fontSizes.messageListDate.messageListSizeSp(),
        ),
    )
    val accountIndicator = if (appearance.showAccountIndicator) {
        MessageItemAccountIndicator(color = item.account.profile.color)
    } else null
    val firstLine = if (appearance.senderAboveSubject) state.senders.displayName else state.subject
    val firstLineContentDescription = if (item.isRead) null else {
        context.getString(R.string.message_list_content_description_unread_prefix, firstLine)
    }
    return if (item.isRead) {
        ReadMessageItem(
            context = context, state = state, preferences = preferences, accountIndicator = accountIndicator,
            onClick = onClick, onLongClick = onLongClick, onAvatarClick = onAvatarClick,
            onFavouriteChange = onFavouriteClick,
            firstLineContentDescription = firstLineContentDescription,
        )
    } else {
        UnreadMessageItem(
            context = context, state = state, preferences = preferences, accountIndicator = accountIndicator,
            onClick = onClick, onLongClick = onLongClick, onAvatarClick = onAvatarClick,
            onFavouriteChange = onFavouriteClick,
            firstLineContentDescription = firstLineContentDescription,
        )
    }
}

internal fun MessageListItem.toMessageItemUi(
    context: Context,
    appearance: MessageListAppearance,
    isSelected: Boolean,
    isActive: Boolean,
    avatar: Avatar?,
): MessageItemUi = MessageItemUi(
    state = if (isRead) MessageItemUi.State.Read else MessageItemUi.State.Unread,
    id = messageUid,
    messageReference = messageReference.toIdentityString(),
    account = Account(
        id = account.id,
        color = account.profile.color,
    ),
    senders = ComposedAddressUi(
        displayName = if (displayName is Spanned) SpannedString(displayName) else displayName.toString(),
        displayNameStyles = buildSenderStyles(),
        avatar = avatar,
        color = contactColor,
    ),
    subject = when {
        subject.isNullOrEmpty() -> context.getString(R.string.general_no_subject)
        appearance.showingThreadedList && threadCount > 1 -> Utility.stripSubject(subject)
        else -> subject
    },
    excerpt = if (isMessageEncrypted) context.getString(R.string.preview_encrypted) else previewText,
    formattedReceivedAt = displayMessageDateTime,
    hasAttachments = hasAttachments,
    starred = isStarred,
    encrypted = isMessageEncrypted,
    answered = isAnswered,
    forwarded = isForwarded,
    selected = isSelected,
    threadCount = if (appearance.showingThreadedList) threadCount else 0,
    active = isActive,
)

internal fun MessageListItem.buildSenderStyles(): ImmutableList<ComposedAddressStyle> = buildList {
    when (val separatorIndex = displayName.indexOf(',')) {
        -1 if !isRead -> add(ComposedAddressStyle.Bold(start = 0))
        in 0..Int.MAX_VALUE if !isRead -> {
            add(ComposedAddressStyle.Bold(start = 0, end = separatorIndex))
            add(ComposedAddressStyle.Regular(start = separatorIndex))
        }

        else -> add(ComposedAddressStyle.Regular(start = 0))
    }
}.toPersistentList()

private fun Int.messageListSizeSp(): Float? = takeIf { it != FontSizes.FONT_DEFAULT && it > 0 }?.toFloat()
