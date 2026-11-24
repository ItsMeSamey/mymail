package app.smallthings.email.legacy.ui.messageview

import app.smallthings.email.compat.legacy.message.controller.MessageReference

// Mailbox IDs combine account bits with a positive database ID. Reserve zero for a direct reader page.
internal const val STANDALONE_MESSAGE_PAGE_ID = 0L

internal data class MessageReaderPage(val reference: MessageReference, val itemId: Long)

/** An existing pager fragment always keeps the message reference in its creation arguments. */
internal class MessageReaderFragmentIds {
    private val owners = mutableMapOf<Long, MessageReference>()
    private val ids = mutableMapOf<MessageReference, Long>()
    private var nextReplacement = -2L // RecyclerView reserves -1.

    fun remember(page: MessageReaderPage) {
        owners[page.itemId] = page.reference
        ids[page.reference] = page.itemId
    }

    fun idFor(reference: MessageReference): Long? = ids[reference]

    fun resolve(pages: List<MessageReaderPage>): List<MessageReaderPage> = pages.map { page ->
        val knownId = ids[page.reference]
        when {
            knownId != null -> if (knownId == page.itemId) page else page.copy(itemId = knownId)
            page.itemId !in owners -> page
            else -> {
                while (nextReplacement in owners || pages.any { it.itemId == nextReplacement }) nextReplacement--
                page.copy(itemId = nextReplacement--).also(::remember)
            }
        }
    }
}

internal fun readerPagesFor(
    reference: MessageReference,
    previousPage: MessageReaderPage?,
    mailboxPages: List<MessageReaderPage>,
    previousPosition: Int? = null,
): List<MessageReaderPage> {
    val retainedPage = previousPage?.takeIf { it.reference == reference }
    val position = mailboxPages.indexOfFirst { it.reference == reference }
    if (position == -1) {
        if (retainedPage == null) return listOf(MessageReaderPage(reference, STANDALONE_MESSAGE_PAGE_ID))
        if (previousPosition == null && retainedPage.itemId == STANDALONE_MESSAGE_PAGE_ID) return listOf(retainedPage)
        // Keep a newly read message between the remaining pages of its unread search.
        // A UID remap can assign its storage ID to a different reference while the reader is open.
        val pages = mailboxPages.filterNotTo(mutableListOf()) { it.itemId == retainedPage.itemId }
        pages.add((previousPosition ?: 0).coerceIn(0, pages.size), retainedPage)
        return pages
    }

    if (retainedPage == null || retainedPage == mailboxPages[position]) return mailboxPages
    // Keep an already-created reader when its mailbox page arrives after a direct open.
    return mailboxPages.mapNotNull { page ->
        when {
            page.reference == reference -> retainedPage
            page.itemId == retainedPage.itemId -> null
            else -> page
        }
    }
}
