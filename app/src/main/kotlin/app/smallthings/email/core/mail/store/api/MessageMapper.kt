package app.smallthings.email.compat.legacy.mailstore

import app.smallthings.email.compat.legacy.message.extractors.PreviewResult
import app.smallthings.email.legacy.mail.Address

fun interface MessageMapper<T> {
    fun map(message: MessageDetailsAccessor): T
}

interface MessageDetailsAccessor {
    val id: Long
    val uidValidity: Long
    val messageServerId: String
    val folderId: Long
    val isInOutbox: Boolean
    val fromAddresses: List<Address>
    val toAddresses: List<Address>
    val ccAddresses: List<Address>
    val messageDate: Long
    val internalDate: Long
    val subject: String?
    val preview: PreviewResult
    val isRead: Boolean
    val isStarred: Boolean
    val isAnswered: Boolean
    val isForwarded: Boolean
    val hasAttachments: Boolean
    val threadRoot: Long
    val threadCount: Int
}
