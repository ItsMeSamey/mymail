package app.smallthings.email.compat.feature.widget.message.list

import app.smallthings.email.compat.legacy.message.controller.MessageReference

internal data class MessageListItem(
    val displayName: String,
    val displayDate: String,
    val subject: String,
    val preview: String,
    val isRead: Boolean,
    val hasAttachments: Boolean,
    val threadCount: Int,
    val accountColor: Int,
    val messageReference: MessageReference,
    val uniqueId: Long,

    val sortMessageDate: Long,
    val sortDatabaseId: Long,
)
