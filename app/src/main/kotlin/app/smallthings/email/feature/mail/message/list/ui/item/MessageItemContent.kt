package app.smallthings.email.legacy.ui.messagelist.item

import android.content.Context
import org.smallthingz.ui.NativeInboxRow as Row
import org.smallthingz.ui.NativeSemanticPalette
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette
import android.text.Spanned
import android.text.SpannedString
import app.smallthings.email.legacy.helper.Utility
import app.smallthings.email.android.R
import app.smallthings.email.legacy.contacts.ContactPictureLoader
import app.smallthings.email.legacy.contacts.NativeContactAvatarRequestStyle
import app.smallthings.email.legacy.ui.messagelist.MessageListItem
import kotlin.time.ExperimentalTime
import app.smallthings.email.feature.mail.message.list.preferences.MessageListPreferences
import app.smallthings.email.feature.mail.message.list.ui.component.organism.NativeMessageItemView
import app.smallthings.email.feature.mail.message.list.ui.state.Avatar
import app.smallthings.email.feature.mail.message.list.ui.state.ComposedAddressUi
import app.smallthings.email.feature.mail.message.list.ui.state.MessageItemUi

internal fun inboxRowProjection(): Row {
    check(Row.isAvailable()) { "Packaged Inbox row component is missing" }
    return Row()
}

internal fun Long.hasRowRole(bit: Int): Boolean = toInt() and bit != 0

internal fun MessageListPreferences.inboxRowFlags(isRead: Boolean, subject: String?, preview: String): Int {
    var flags = Row.SHOW_STAR
    if (isRead) flags = flags or Row.READ
    if (groupConversations) flags = flags or Row.GROUPED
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
    formattedReceivedAt: String,
    isActive: Boolean,
    isSelected: Boolean,
    contactsPictureLoader: ContactPictureLoader,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onAvatarClick: () -> Unit,
    onFavouriteClick: (Boolean) -> Unit,
    preferences: MessageListPreferences,
    recycledView: NativeMessageItemView? = null,
    resolveColors: (Context) -> NativeSemanticPalette = { it.nativeSemanticPalette() },
    projection: Row,
): NativeMessageItemView {
    val colors = resolveColors(context)
    var flags = preferences.inboxRowFlags(item.isRead, item.subject, item.previewText)
    if (isSelected) flags = flags or Row.SELECTED
    if (isActive) flags = flags or Row.ACTIVE
    if (item.isStarred) flags = flags or Row.STARRED
    if (item.isAnswered) flags = flags or Row.ANSWERED
    if (item.isForwarded) flags = flags or Row.FORWARDED
    if (item.hasAttachments) flags = flags or Row.ATTACHMENTS
    if (preferences.showAccountIndicator) flags = flags or Row.ACCOUNT_INDICATOR
    if (item.isMessageEncrypted) flags = flags or Row.ENCRYPTED
    if (colors.surfaceVariant == colors.surfaceContainerHigh) flags = flags or Row.SELECTION_COLORS_COLLIDE
    val plan = projection.project(flags, item.threadCount, preferences.excerptLines)
    val avatar = when {
        !plan.hasRowRole(Row.AVATAR_ACTION) -> null
        item.displayAddress == null -> Avatar.Icon(R.drawable.message_list_check)
        else -> Avatar.ImageRequest(contactsPictureLoader.contactImageModel(item.displayAddress), NativeContactAvatarRequestStyle)
    }
    val state = item.toMessageItemUi(context, formattedReceivedAt, avatar, plan)
    val accountColor = if (plan.hasRowRole(Row.ACCOUNT)) item.account.profile.color else null
    return recycledView?.apply {
        bindProjected(state, preferences, accountColor, colors, plan)
    } ?: NativeMessageItemView(
        context = context, state = state, preferences = preferences, accountColor = accountColor,
        onClick = onClick, onLongClick = onLongClick, onAvatarClick = onAvatarClick,
        onFavouriteChange = onFavouriteClick,
        resolveColors = resolveColors, initialColors = colors, initialPlan = plan, projection = projection,
    )
}

private fun MessageListItem.toMessageItemUi(
    context: Context,
    formattedReceivedAt: String,
    avatar: Avatar?,
    plan: Long,
): MessageItemUi = MessageItemUi(
    senders = ComposedAddressUi(
        displayName = if (displayName is Spanned) SpannedString.valueOf(displayName) else displayName.toString(),
        avatar = avatar,
        color = contactColor,
    ),
    subject = when {
        plan.hasRowRole(Row.NO_SUBJECT) -> context.getString(R.string.general_no_subject)
        plan.hasRowRole(Row.STRIP_SUBJECT) -> Utility.stripSubject(subject.orEmpty())
        else -> subject.orEmpty()
    },
    excerpt = if (plan.hasRowRole(Row.ENCRYPTED_PREVIEW)) context.getString(R.string.preview_encrypted) else previewText,
    formattedReceivedAt = formattedReceivedAt,
    threadCount = threadCount,
)
