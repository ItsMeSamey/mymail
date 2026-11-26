package app.smallthings.email.legacy.ui.messageview

import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.legacy.ui.messagelist.MessageListInfo

// Mailbox IDs combine account bits with a positive database ID. Reserve zero for a direct reader page.
internal const val STANDALONE_MESSAGE_PAGE_ID = 0L

internal data class MessageReaderPage(val reference: MessageReference, val itemId: Long)

/** An existing pager fragment always keeps the message reference in its creation arguments. */
internal class MessageReaderFragmentIds {
    private var owners = mutableMapOf<Long, MessageReference>()
    private var ids = mutableMapOf<MessageReference, Long>()
    private var nextReplacement = -2L // RecyclerView reserves -1.
    var revision = 0L
        private set

    // Copy only identities handed to FragmentStateAdapter or reserved after a UID remap.
    fun copyForUpdate() = MessageReaderFragmentIds().also { copy ->
        copy.owners.putAll(owners)
        copy.ids.putAll(ids)
        copy.nextReplacement = nextReplacement
        copy.revision = revision
    }

    fun adopt(update: MessageReaderFragmentIds) {
        owners = update.owners
        ids = update.ids
        nextReplacement = update.nextReplacement
        revision = update.revision
    }

    fun remember(page: MessageReaderPage) {
        if (ids[page.reference] == page.itemId) return
        revision++
        owners[page.itemId] = page.reference
        ids[page.reference] = page.itemId
    }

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

internal data class ReaderLoadingHeader(val subject: String?, val correspondent: String)

/** The exact single-message row supplies both labels. No body or thread summary is exposed. */
internal fun MessageListInfo.loadingHeader(reference: MessageReference): ReaderLoadingHeader? {
    val row = messageListItems.getOrNull(readerMailbox.positionOf(reference)) ?: return null
    if (row.messageReference != reference || row.threadCount > 1) return null
    val correspondent = row.displayName.toString()
    if (row.subject.isNullOrEmpty() && correspondent.isBlank()) return null
    return ReaderLoadingHeader(row.subject, correspondent)
}

/** ViewPager2 supplies the lower of the two partially visible positions, independent of layout direction. */
internal fun readerDragTarget(selected: Int, lowerVisible: Int): Int? = when {
    selected < 0 || lowerVisible < 0 -> null
    lowerVisible == selected -> selected + 1
    lowerVisible == selected - 1 -> lowerVisible
    else -> null
}
