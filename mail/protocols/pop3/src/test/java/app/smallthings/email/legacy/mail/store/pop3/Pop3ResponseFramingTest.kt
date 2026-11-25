package app.smallthings.email.legacy.mail.store.pop3

import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.legacy.mail.FetchProfile
import app.smallthings.email.legacy.mail.internet.BinaryTempFileBody
import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.junit.Test

class Pop3ResponseFramingTest {
    @Test
    fun unterminatedRetrFallbackCannotMarkParsedPrefixAsFull() {
        assertIncompleteRetr("truncated")
    }

    @Test
    fun bareLfAfterADotCannotCompleteRetr() {
        assertIncompleteRetr(".\n")
    }

    private fun assertIncompleteRetr(incompleteBody: String) {
        BinaryTempFileBody.setTempDirectory(File(System.getProperty("java.io.tmpdir")))
        val connection = mock<Pop3Connection>()
        whenever(connection.executeSimpleCommand("STAT")).thenReturn("+OK 1 200")
        whenever(connection.readLine()).thenReturn("1 synthetic-uid", ".")
        whenever(connection.isTopNotAdvertised).thenReturn(true)
        whenever(connection.inputStream).thenReturn("Subject: fixture\r\n\r\n$incompleteBody".byteInputStream())
        val store = mock<Pop3Store> { on { createConnection() } doReturn connection }
        val folder = Pop3Folder(store, Pop3Folder.INBOX)
        folder.open()
        val message = folder.getMessages(1, 1, null).single()
        val profile = FetchProfile().apply { add(FetchProfile.Item.BODY_SANE) }

        assertThrows(MessagingException::class.java) { folder.fetch(listOf(message), profile, null, 76) }

        verify(connection).executeSimpleCommand("RETR 1")
        assertFalse(message.isSet(Flag.X_DOWNLOADED_FULL))
        verify(connection).close()
    }

    @Test
    fun terminatorUnstuffsBodyAndLeavesNextReplyUntouched() {
        val wire = "..first\r\nsecond\r\n.\r\n+OK next\r\n".byteInputStream()
        val message = Pop3ResponseInputStream(wire)
        assertEquals(".first\r\nsecond\r\n", message.readBytes().decodeToString())
        assertEquals(-1, message.read())
        assertEquals("+OK next\r\n", wire.readBytes().decodeToString())
    }

    @Test
    fun truncatedOrMalformedTerminatorRemainsFailedAcrossBulkReads() {
        for (ending in listOf("", ".", ".\r", ".\rX\r\n.\r\n")) {
            val message = Pop3ResponseInputStream(("header\r\n" + ending).byteInputStream())
            assertThrows(IOException::class.java) { message.readBytes() }
            assertThrows(IOException::class.java) { message.read() }
        }
    }
}
