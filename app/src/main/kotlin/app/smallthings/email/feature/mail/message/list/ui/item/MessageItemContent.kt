package app.smallthings.email.legacy.ui.messagelist.item

import android.content.Context
import org.smallthingz.ui.NativeInboxRow as Row
import org.smallthingz.ui.NativeSemanticPalette
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette
import android.text.Spanned
import android.text.SpannedString
import app.smallthings.email.legacy.FontSizes
import app.smallthings.email.legacy.helper.Utility
import app.smallthings.email.android.R
import app.smallthings.email.legacy.contacts.ContactPictureLoader
import app.smallthings.email.legacy.contacts.NativeContactAvatarRequestStyle
import app.smallthings.email.legacy.ui.messagelist.MessageListAppearance
import app.smallthings.email.legacy.ui.messagelist.MessageListItem
import kotlin.time.ExperimentalTime
import app.smallthings.email.feature.mail.message.list.preferences.MessageListPreferences
import app.smallthings.email.feature.mail.message.list.preferences.MessageListTypography
import app.smallthings.email.feature.mail.message.list.ui.component.config.MessageItemAccountIndicator
import app.smallthings.email.feature.mail.message.list.ui.component.organism.NativeMessageItemView
import app.smallthings.email.feature.mail.message.list.ui.state.Avatar
import app.smallthings.email.feature.mail.message.list.ui.state.ComposedAddressUi
import app.smallthings.email.feature.mail.message.list.ui.state.MessageItemUi

private fun Long.has(bit: Int, fallback: Boolean): Boolean =
    if (this == Row.UNAVAILABLE) fallback else toInt() and bit != 0

internal fun MessageListPreferences.inboxRowFlags(isRead: Boolean, subject: String?, preview: String): Int {
    var flags = if (isRead) Row.READ else 0
    if (groupConversations) flags = flags or Row.GROUPED
    if (showFavouriteButton) flags = flags or Row.SHOW_STAR
    if (showMessageAvatar) flags = flags or Row.SHOW_AVATAR
    if (senderAboveSubject) flags = flags or Row.SENDER_FIRST
    if (!subject.isNullOrEmpty()) flags = flags or Row.HAS_SUBJECT
    if (preview.isNotEmpty()) flags = flags or Row.HAS_PREVIEW
    return flags
}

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
    recycledView: NativeMessageItemView? = null,
    resolveColors: (Context) -> NativeSemanticPalette = { it.nativeSemanticPalette() },
    projection: Row?,
): NativeMessageItemView {
    val colors = resolveColors(context)
    val preferences = appearance.rowPreferences(recycledView?.boundPreferences)
    val plan = if (projection == null) Row.UNAVAILABLE else {
        var flags = preferences.inboxRowFlags(item.isRead, item.subject, item.previewText)
        if (isSelected) flags = flags or Row.SELECTED
        if (isActive) flags = flags or Row.ACTIVE
        if (item.isStarred) flags = flags or Row.STARRED
        if (item.isAnswered) flags = flags or Row.ANSWERED
        if (item.isForwarded) flags = flags or Row.FORWARDED
        if (item.hasAttachments) flags = flags or Row.ATTACHMENTS
        if (appearance.showAccountIndicator) flags = flags or Row.ACCOUNT_INDICATOR
        if (item.isMessageEncrypted) flags = flags or Row.ENCRYPTED
        if (colors.surfaceVariant == colors.surfaceContainerHigh) flags = flags or Row.SELECTION_COLORS_COLLIDE
        projection.project(flags, item.threadCount, appearance.previewLines)
    }
    val avatar = when {
        !plan.has(Row.AVATAR_ACTION, appearance.showContactPicture) -> null
        item.displayAddress == null -> Avatar.Icon(R.drawable.message_list_check)
        else -> Avatar.ImageRequest(contactsPictureLoader.contactImageModel(item.displayAddress), NativeContactAvatarRequestStyle)
    }
    val state = item.toMessageItemUi(context, appearance, isSelected, isActive, avatar, plan)
    val accountIndicator = if (plan.has(Row.ACCOUNT, appearance.showAccountIndicator)) {
        MessageItemAccountIndicator(color = item.account.profile.color)
    } else null
    val firstLine = if (plan.has(Row.SENDER_TITLE, appearance.senderAboveSubject)) state.senders.displayName else state.subject
    val unread = plan.has(Row.BOLD, !item.isRead)
    val firstLineContentDescription = if (!unread) null else {
        context.getString(R.string.message_list_content_description_unread_prefix, firstLine)
    }
    return recycledView?.apply {
        bindProjected(state, preferences, accountIndicator, firstLineContentDescription, colors, plan)
    } ?: NativeMessageItemView(
        context = context, state = state, preferences = preferences, accountIndicator = accountIndicator,
        onClick = onClick, onLongClick = onLongClick, onAvatarClick = onAvatarClick,
        onFavouriteChange = onFavouriteClick, firstLineContentDescription = firstLineContentDescription,
        resolveColors = resolveColors, initialColors = colors, initialPlan = plan, projection = projection,
    )
}

private fun MessageListItem.toMessageItemUi(
    context: Context,
    appearance: MessageListAppearance,
    isSelected: Boolean,
    isActive: Boolean,
    avatar: Avatar?,
    plan: Long,
): MessageItemUi = MessageItemUi(
    state = if (isRead) MessageItemUi.State.Read else MessageItemUi.State.Unread,
    senders = ComposedAddressUi(
        displayName = if (displayName is Spanned) SpannedString.valueOf(displayName) else displayName.toString(),
        avatar = avatar,
        color = contactColor,
    ),
    subject = when {
        plan.has(Row.NO_SUBJECT, subject.isNullOrEmpty()) -> context.getString(R.string.general_no_subject)
        plan.has(Row.STRIP_SUBJECT, appearance.showingThreadedList && threadCount > 1) -> Utility.stripSubject(subject.orEmpty())
        else -> subject.orEmpty()
    },
    excerpt = if (plan.has(Row.ENCRYPTED_PREVIEW, isMessageEncrypted)) context.getString(R.string.preview_encrypted) else previewText,
    formattedReceivedAt = displayMessageDateTime,
    hasAttachments = hasAttachments,
    starred = isStarred,
    answered = isAnswered,
    forwarded = isForwarded,
    selected = isSelected,
    threadCount = if (appearance.showingThreadedList) threadCount else 0,
    active = isActive,
)

internal fun MessageListAppearance.rowPreferences(previous: MessageListPreferences? = null): MessageListPreferences {
    val sender = fontSizes.messageListSender.messageListSizeSp()
    val subject = fontSizes.messageListSubject.messageListSizeSp()
    val preview = fontSizes.messageListPreview.messageListSizeSp()
    val date = fontSizes.messageListDate.messageListSizeSp()
    if (previous != null && previous.density == density && previous.groupConversations == showingThreadedList &&
        previous.showMessageAvatar == showContactPicture && previous.showFavouriteButton == stars &&
        previous.senderAboveSubject == senderAboveSubject && previous.excerptLines == previewLines &&
        previous.dateTimeFormat == dateTimeFormat && previous.typography.senderSizeSp == sender &&
        previous.typography.subjectSizeSp == subject && previous.typography.previewSizeSp == preview &&
        previous.typography.dateSizeSp == date && !previous.showCorrespondentNames) return previous
    return MessageListPreferences(
        density = density, groupConversations = showingThreadedList, showCorrespondentNames = false,
        showMessageAvatar = showContactPicture, showFavouriteButton = stars, senderAboveSubject = senderAboveSubject,
        excerptLines = previewLines, dateTimeFormat = dateTimeFormat,
        typography = MessageListTypography(senderSizeSp = sender, subjectSizeSp = subject,
            previewSizeSp = preview, dateSizeSp = date),
    )
}

private fun Int.messageListSizeSp(): Float? = takeIf { it != FontSizes.FONT_DEFAULT && it > 0 }?.toFloat()
