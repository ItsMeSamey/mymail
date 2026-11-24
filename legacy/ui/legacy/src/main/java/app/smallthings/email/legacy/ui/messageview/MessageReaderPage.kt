package app.smallthings.email.legacy.ui.messageview

import app.smallthings.email.compat.legacy.message.controller.MessageReference

// Mailbox IDs combine account bits with a positive database ID. Reserve zero for a direct reader page.
internal const val STANDALONE_MESSAGE_PAGE_ID = 0L

internal data class MessageReaderPage(val reference: MessageReference, val itemId: Long)

internal fun readerPagesFor(
    reference: MessageReference,
    previousPage: MessageReaderPage?,
    mailboxPages: List<MessageReaderPage>,
): List<MessageReaderPage> {
    val retainedPage = previousPage?.takeIf { it.reference == reference }
    val position = mailboxPages.indexOfFirst { it.reference == reference }
    if (position == -1) {
        // Reading can remove a message from an unread search. Keep its reader open.
        return listOf(retainedPage ?: MessageReaderPage(reference, STANDALONE_MESSAGE_PAGE_ID))
    }

    if (retainedPage == null || retainedPage == mailboxPages[position]) return mailboxPages
    // Keep an already-created reader when its mailbox page arrives after a direct open.
    return mailboxPages.toMutableList().apply { set(position, retainedPage) }
}
