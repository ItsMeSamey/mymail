package app.smallthings.email.legacy.mail.store.pop3

import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.legacy.mail.filter.PeekableInputStream
import java.io.IOException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test
import org.mockito.kotlin.doCallRealMethod
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class Pop3DeletionCommitTest {
    private val connection = mock<Pop3Connection>()
    private val store = mock<Pop3Store> { on { createConnection() } doReturn connection }
    private val folder = Pop3Folder(store, Pop3Folder.INBOX)

    private fun mailbox() {
        whenever(connection.executeSimpleCommand("STAT")).thenReturn("+OK 2 200")
        whenever(connection.executeSimpleCommand("UIDL")).thenReturn("+OK")
        listing("1 first", "2 second", ".")
        whenever(connection.executeSimpleCommand("DELE 1")).thenReturn("+OK")
        whenever(connection.executeSimpleCommand("DELE 2")).thenReturn("+OK")
        whenever(connection.executeSimpleCommand("QUIT")).thenReturn("+OK")
    }

    private fun listing(vararg lines: String) {
        val wire = lines.joinToString("\r\n", postfix = "\r\n")
        whenever(connection.inputStream).thenReturn(PeekableInputStream(wire.byteInputStream(), Pop3Wire.BODY_WINDOW))
    }

    @Test
    fun retrySkipsAbsentUidAndCommitsSurvivingRequestedUidOnly() {
        mailbox()
        val requested = listOf("absent", "second", "second")
        doCallRealMethod().whenever(store).deleteMessages(Pop3Folder.INBOX, requested)
        store.deleteMessages(Pop3Folder.INBOX, requested)
        verify(store, never()).getFolder(Pop3Folder.INBOX)
        verify(connection, never()).executeSimpleCommand("DELE 1")
        verify(connection).executeSimpleCommand("DELE 2")
        verify(connection).executeSimpleCommand("QUIT")
        verify(connection).close()
    }

    @Test
    fun duplicatesOfAnUnrequestedUidAllowDeletingTheRequestedMessage() {
        mailbox()
        whenever(connection.executeSimpleCommand("STAT")).thenReturn("+OK 3 300")
        listing("1 duplicate", "2 second", "3 duplicate", ".")

        folder.deleteMessages(listOf("second"))

        verify(connection, never()).executeSimpleCommand("DELE 1")
        verify(connection).executeSimpleCommand("DELE 2")
        verify(connection, never()).executeSimpleCommand("DELE 3")
        verify(connection).executeSimpleCommand("QUIT")
    }

    @Test
    fun duplicateRequestedUidFailsBeforeAnyMarks() {
        mailbox()
        listing("1 duplicate", "2 duplicate", ".")

        val failure = assertThrows(MessagingException::class.java) { folder.deleteMessages(listOf("duplicate")) }

        assertFalse(failure.isPermanentFailure)
        verify(connection, never()).executeSimpleCommand("DELE 1")
        verify(connection, never()).executeSimpleCommand("DELE 2")
        verify(connection, never()).executeSimpleCommand("QUIT")
        verify(connection).close()
    }

    @Test
    fun rejectedMarkRollsBackEarlierMarksWithoutQuit() {
        mailbox()
        whenever(connection.executeSimpleCommand("DELE 2")).thenThrow(Pop3ErrorResponse("-ERR unavailable"))
        val failure = assertThrows(MessagingException::class.java) { folder.deleteMessages(listOf("first", "second")) }
        assertFalse(failure.isPermanentFailure)
        verify(connection).executeSimpleCommand("DELE 1")
        verify(connection, never()).executeSimpleCommand("QUIT")
        verify(connection).close()
    }

    @Test
    fun lostCommitReplyIsRetryable() {
        mailbox()
        whenever(connection.executeSimpleCommand("QUIT")).thenThrow(IOException("lost"))
        val failure = assertThrows(MessagingException::class.java) { folder.deleteMessages(listOf("first")) }
        assertFalse(failure.isPermanentFailure)
        verify(connection).close()
    }

    @Test
    fun missingOrInvalidCommitAcknowledgementIsRetryable() {
        for (reply in listOf(null, "+ continue", "+OKAY")) {
            mailbox()
            whenever(connection.executeSimpleCommand("QUIT")).thenReturn(reply)

            val failure = assertThrows(MessagingException::class.java) { folder.deleteMessages(listOf("first")) }

            assertFalse(failure.isPermanentFailure)
        }
    }

    @Test
    fun negativeCommitAcknowledgementIsRetryable() {
        mailbox()
        whenever(connection.executeSimpleCommand("QUIT")).thenThrow(Pop3ErrorResponse("-ERR update failed"))

        val failure = assertThrows(MessagingException::class.java) { folder.deleteMessages(listOf("first")) }

        assertFalse(failure.isPermanentFailure)
        verify(connection).close()
    }

    @Test
    fun setFlagsDelegatesToTheStoreInsteadOfUsingTheReadersConnection() {
        folder.setFlags(listOf(Pop3Message("first")), setOf(Flag.DELETED), true)

        verify(store).deleteMessages(Pop3Folder.INBOX, listOf("first"))
        verify(store, never()).createConnection()
    }

    @Test
    fun incompleteListingCannotProveDeletion() {
        mailbox()
        listing("2 second", ".")
        val failure = assertThrows(MessagingException::class.java) { folder.deleteMessages(listOf("first")) }
        assertFalse(failure.isPermanentFailure)
        verify(connection, never()).executeSimpleCommand("QUIT")
    }
}
