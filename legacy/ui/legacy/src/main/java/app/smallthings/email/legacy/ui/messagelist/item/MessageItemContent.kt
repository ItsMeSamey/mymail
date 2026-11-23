package app.smallthings.email.legacy.ui.messagelist.item

import android.content.Context
import android.view.View
import app.smallthings.email.compat.core.android.common.contact.ContactRepository
import app.smallthings.email.legacy.ui.messagelist.MessageListAppearance
import app.smallthings.email.legacy.ui.messagelist.MessageListItem
import kotlin.time.ExperimentalTime
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toPersistentList
import app.smallthings.email.feature.account.avatar.AvatarMonogramCreator
import app.smallthings.email.feature.mail.message.list.preferences.MessageListPreferences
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
    contactRepository: ContactRepository,
    avatarMonogramCreator: AvatarMonogramCreator,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onAvatarClick: () -> Unit,
    onFavouriteClick: (Boolean) -> Unit,
    appearance: MessageListAppearance,
): View {
    val uri = contactRepository.getPhotoUri(item.displayAddress?.address ?: "")
    val monogram = avatarMonogramCreator.create(item.displayName.toString(), item.displayAddress?.address)
    val state = item.toMessageItemUi(appearance.showContactPicture, isSelected, isActive, monogram, uri?.toString())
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
    )
    val accountIndicator = if (appearance.showAccountIndicator) {
        MessageItemAccountIndicator(color = item.account.profile.color)
    } else null
    return if (item.isRead) {
        ReadMessageItem(
            context = context, state = state, preferences = preferences, accountIndicator = accountIndicator,
            onClick = onClick, onLongClick = onLongClick, onAvatarClick = onAvatarClick,
            onFavouriteChange = onFavouriteClick,
        )
    } else {
        UnreadMessageItem(
            context = context, state = state, preferences = preferences, accountIndicator = accountIndicator,
            onClick = onClick, onLongClick = onLongClick, onAvatarClick = onAvatarClick,
            onFavouriteChange = onFavouriteClick,
        )
    }
}

internal fun MessageListItem.toMessageItemUi(
    showContactPicture: Boolean,
    isSelected: Boolean,
    isActive: Boolean,
    monogram: String,
    url: String?,
): MessageItemUi = MessageItemUi(
    state = if (isRead) MessageItemUi.State.Read else MessageItemUi.State.Unread,
    id = messageUid,
    messageReference = messageReference.toIdentityString(),
    account = Account(
        id = account.id,
        color = account.profile.color,
    ),
    senders = ComposedAddressUi(
        displayName = displayAddress?.address ?: "",
        displayNameStyles = buildSenderStyles(),
        avatar = when {
            !showContactPicture -> null
            showContactPicture && url != null -> Avatar.Image(url = url)
            else -> Avatar.Monogram(monogram)
        },
        color = contactColor,
    ),
    subject = subject ?: "n/a",
    excerpt = previewText,
    formattedReceivedAt = displayMessageDateTime,
    hasAttachments = hasAttachments,
    starred = isStarred,
    encrypted = isMessageEncrypted,
    answered = isAnswered,
    forwarded = isForwarded,
    selected = isSelected,
    threadCount = threadCount,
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
