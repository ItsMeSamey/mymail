package app.smallthings.email.legacy.ui.messageview

import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.feature.account.AccountIdFactory
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNotEqualTo
import org.junit.Test

class MessageReaderPageTest {
    private val accountId = AccountIdFactory.of("6b84207b-25de-4dab-97c3-953bbf03fec6")
    private val selected = MessageReference(accountId, 1, "selected")
    private val neighbor = MessageReaderPage(MessageReference(accountId, 1, "neighbor"), 42)

    @Test
    fun opensRequestedMessageEvenBeforeMailboxLoads() {
        val result = readerPagesFor(selected, previousPage = null, mailboxPages = emptyList())

        assertThat(result).isEqualTo(listOf(MessageReaderPage(selected, STANDALONE_MESSAGE_PAGE_ID)))
    }

    @Test
    fun keepsSelectedMessageOpenAfterItLeavesAnUnreadFilter() {
        val selectedPage = MessageReaderPage(selected, 43)
        val next = MessageReaderPage(selected.copy(uid = "next"), 44)
        val result = readerPagesFor(selected, selectedPage, listOf(neighbor, next), previousPosition = 1)

        assertThat(result).isEqualTo(listOf(neighbor, selectedPage, next))
    }

    @Test
    fun shrinkingMailboxClampsFormerPositionAndKeepsReaderIdsUniqueAfterUidRemap() {
        val selectedPage = MessageReaderPage(selected, 43)
        val remapped = selectedPage.copy(reference = selected.copy(uid = "remapped"))
        val result = readerPagesFor(selected, selectedPage, listOf(neighbor, remapped), previousPosition = 4)

        assertThat(result).isEqualTo(listOf(neighbor, selectedPage))
    }

    @Test
    fun swipingAfterUidRemapDoesNotReuseThePreviousMessageFragment() {
        val old = MessageReaderPage(selected, 43)
        val remapped = old.copy(reference = selected.copy(uid = "server-uid"))
        val mailbox = listOf(remapped, neighbor)
        val ids = MessageReaderFragmentIds().apply { remember(old) }

        val whileOpen = ids.resolve(readerPagesFor(selected, old, mailbox, previousPosition = 0))
        assertThat(whileOpen).isEqualTo(listOf(old, neighbor))

        val afterSwipe = ids.resolve(readerPagesFor(neighbor.reference, neighbor, mailbox, previousPosition = 1))
        assertThat(afterSwipe.map { it.reference }).isEqualTo(listOf(remapped.reference, neighbor.reference))
        assertThat(afterSwipe.first().itemId).isNotEqualTo(old.itemId)
        assertThat(afterSwipe.last()).isEqualTo(neighbor)
        assertThat(ids.resolve(mailbox)).isEqualTo(afterSwipe)
    }

    @Test
    fun sameFolderAndUidInAnotherAccountCannotReplaceTheRequestedMessage() {
        val otherAccountId = AccountIdFactory.of("dd45e029-9858-4f43-9228-cef9d6a7d24f")
        val otherPage = MessageReaderPage(selected.copy(accountId = otherAccountId), 44)
        val result = readerPagesFor(selected, previousPage = otherPage, mailboxPages = listOf(otherPage))

        assertThat(result).isEqualTo(listOf(MessageReaderPage(selected, STANDALONE_MESSAGE_PAGE_ID)))
    }

    @Test
    fun keepsDirectPagerIdentityWhenMailboxArrivesWithNeighbors() {
        val standalone = MessageReaderPage(selected, STANDALONE_MESSAGE_PAGE_ID)
        val result = readerPagesFor(
            reference = selected,
            previousPage = standalone,
            mailboxPages = listOf(neighbor, MessageReaderPage(selected, 43)),
        )

        assertThat(result).isEqualTo(listOf(neighbor, standalone))
    }
}
