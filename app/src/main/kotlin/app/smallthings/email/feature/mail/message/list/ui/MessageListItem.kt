package app.smallthings.email.legacy.ui.messagelist

import androidx.annotation.ColorInt
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.core.android.account.LegacyAccount

data class MessageListItem(
    val account: LegacyAccount,
    val subject: String?,
    val threadCount: Int,
    val messageDate: Long,
    val internalDate: Long,
    val displayName: CharSequence,
    val displayAddress: Address?,
    val displayMessageDateTime: String,
    val previewText: String,
    val isMessageEncrypted: Boolean,
    val isRead: Boolean,
    val isStarred: Boolean,
    val isAnswered: Boolean,
    val isForwarded: Boolean,
    val hasAttachments: Boolean,
    val uniqueId: Long,
    val folderId: Long,
    val messageUid: String,
    val databaseId: Long,
    val threadRoot: Long,
    @get:ColorInt
    val contactColor: Int,
    val isInOutbox: Boolean = false,
    val fromAddress: Address? = null,
    val uidValidity: Long = 0,
) {
    val messageReference: MessageReference
        get() = MessageReference(account.id, folderId, messageUid)
}

/** Stable row IDs are presentation keys, not mailbox identities. A held action
 * also needs the same local message, UID epoch and (only in grouped mode) root. */
internal fun MessageListItem.sameActionIdentity(other: MessageListItem, grouped: Boolean): Boolean =
    account.id == other.account.id && folderId == other.folderId && databaseId == other.databaseId &&
        messageUid == other.messageUid && uidValidity == other.uidValidity && (!grouped || threadRoot == other.threadRoot)
