package app.smallthings.email.legacy.mail.store.pop3

import app.smallthings.email.legacy.logging.Log
import app.smallthings.email.legacy.mail.LegacyMailLib
import net.thunderbird.components.core.logging.Logger
import net.thunderbird.components.core.logging.testing.TestLogger
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.mockito.Mockito.mockingDetails
import assertk.assertThat
import assertk.assertions.hasSize
import assertk.assertions.isEqualTo
import assertk.assertions.isNotNull
import assertk.assertions.isSameInstanceAs
import app.smallthings.email.legacy.mail.AuthenticationFailedException
import app.smallthings.email.legacy.mail.Body
import app.smallthings.email.legacy.mail.FetchProfile
import app.smallthings.email.legacy.mail.MessageRetrievalListener
import app.smallthings.email.legacy.mail.filter.PeekableInputStream
import app.smallthings.email.legacy.mail.internet.BinaryTempFileBody
import app.smallthings.email.legacy.mail.store.pop3.Pop3Commands.STAT_COMMAND
import app.smallthings.email.legacy.mail.testing.crlf
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import app.smallthings.email.core.common.exception.MessagingException
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.mockito.kotlin.stubbing

class Pop3FolderTest {
    private val connection = mock<Pop3Connection> {
        on { executeSimpleCommand(STAT_COMMAND) } doReturn "+OK $MESSAGE_COUNT 0"
        on { isOpen } doReturn true
    }
    private val store = mock<Pop3Store> {
        on { createConnection() } doReturn connection
    }
    private val messageRetrievalListener = mock<MessageRetrievalListener<Pop3Message>>()
    private val folder = Pop3Folder(store, Pop3Folder.INBOX)

    @Before
    fun setUp() {
        Log.logger = TestLogger()
        BinaryTempFileBody.setTempDirectory(File(System.getProperty("java.io.tmpdir")))
    }

    @Test
    fun uidlAtMaximumMessageNumberCompletesAndReusesTheCache() {
        val end = Int.MAX_VALUE
        val first = end - 1
        stubbing(connection) {
            on { executeSimpleCommand(STAT_COMMAND) } doReturn "+OK $end 0"
            on { executeSimpleCommand("UIDL $first") } doReturn "+OK $first earlier"
            on { executeSimpleCommand("UIDL $end") } doReturn "+OK $end latest"
        }
        folder.open()

        val pair = folder.getMessages(first, end, messageRetrievalListener)
        assertThat(pair.map { it.uid }).isEqualTo(listOf("earlier", "latest"))
        assertThat(folder.getMessages(end, end, null).single()).isSameInstanceAs(pair.last())
        verify(connection).executeSimpleCommand("UIDL $first")
        verify(connection).executeSimpleCommand("UIDL $end")
    }

    @Test
    fun sparseBulkUidlAtMaximumMessageNumberKeepsNumericOrder() {
        val end = Int.MAX_VALUE
        val first = end - 49
        stubbing(connection) {
            on { executeSimpleCommand(STAT_COMMAND) } doReturn "+OK $end 0"
        }
        reply("$end latest\r\n$first earlier\r\n.\r\n")
        folder.open()

        val result = folder.getMessages(first, end, messageRetrievalListener)
        assertThat(result.map { it.uid }).isEqualTo(listOf("earlier", "latest"))
        verify(connection).executeSimpleCommand(Pop3Commands.UIDL_COMMAND)
    }

    @Test
    fun uidlRangeSkipsWholeBatchesButKeepsTheFirstMatchAndDrainsTheReply() {
        val skipped = "1 older\r\n".repeat(64)
        reply(skipped + "4 last\r\n2 first\r\n2 duplicate\r\n5 later\r\n.\r\n+OK next\r\n")
        folder.open()

        val result = folder.getMessages(2, 4, messageRetrievalListener)

        assertThat(result.map { it.uid }).isEqualTo(listOf("first", "last"))
        assertThat(Pop3Wire.readLine(connection.inputStream)).isEqualTo("+OK next")
    }

    @Test
    fun uidlRangeDoesNotMaskMalformedNumbersAfterTheRequestedRow() {
        reply("2 selected\r\n2147483648 later\r\n.\r\n")
        folder.open()

        val failure = assertThrows(MessagingException::class.java) {
            folder.getMessages(2, 2, messageRetrievalListener)
        }
        assertThat(failure.cause?.message).isEqualTo("POP3 reply contains an invalid numeric field")
    }

    @Test
    fun uidlDiagnosticsOmitServerData() {
        val marker = "uidl-marker@example.invalid"
        reply("1 $marker\r\n.\r\n")
        val logger = mock<Logger>()
        val previousLogger = Log.logger
        val previousDebug = LegacyMailLib.isDebug()
        Log.logger = logger
        LegacyMailLib.setDebug(true)
        try {
            folder.open()
            val messages = folder.getMessages(1, 1, messageRetrievalListener)
            assertThat(messages.single().uid).isEqualTo(marker)

            val diagnostics = mockingDetails(logger).invocations.flatMap { invocation ->
                invocation.arguments.filterIsInstance<Function0<*>>().map { it.invoke().toString() }
            }
            assertTrue(diagnostics.any { it.contains("Indexed POP3 message number") })
            assertFalse(diagnostics.any { it.contains(marker) })
        } finally {
            LegacyMailLib.setDebug(previousDebug)
            Log.logger = previousLogger
        }
    }

    @Test
    fun invalidNumericReplyDoesNotExposeServerToken() {
        val marker = "numeric-marker@example.invalid"
        reply("$marker synthetic-uid\r\n.\r\n")
        folder.open()

        val exception = assertThrows(MessagingException::class.java) {
            folder.getMessages(1, 1, messageRetrievalListener)
        }
        val cause = exception.cause
        assertThat(cause?.message).isEqualTo("POP3 reply contains an invalid numeric field")
        assertThat(cause?.cause).isEqualTo(null)
    }

    @Test
    fun listingFramingFailurePrecedesBadRowsUnlessThePhysicalBatchIsComplete() {
        folder.open()
        reply("not-a-number synthetic-uid\r\n\r")
        val incomplete = assertThrows(MessagingException::class.java) {
            folder.getMessages(1, 1, messageRetrievalListener)
        }
        assertThat(incomplete.cause?.message).isEqualTo("Incomplete POP3 reply line")

        reply("not-a-number synthetic-uid\r\n" + "\r\n".repeat(63) + "unused")
        val closedBatch = assertThrows(MessagingException::class.java) {
            folder.getMessages(1, 1, messageRetrievalListener)
        }
        assertThat(closedBatch.cause?.message).isEqualTo("POP3 reply contains an invalid numeric field")
    }

    @Test(expected = MessagingException::class)
    fun `open() without Inbox folder should throw`() {
        val folder = Pop3Folder(store, "TestFolder")

        folder.open()
    }

    @Test
    fun `open() without Inbox folder should not call Pop3Store_createConnection()`() {
        val folder = Pop3Folder(store, "TestFolder")

        try {
            folder.open()
        } catch (ignored: Exception) {
        }

        verify(store, never()).createConnection()
    }

    @Test(expected = MessagingException::class)
    fun `open() with exception when creating a connection should throw`() {
        stubbing(store) {
            on { createConnection() } doThrow MessagingException("Test")
        }

        folder.open()
    }

    @Test(expected = AuthenticationFailedException::class)
    fun `open() with failed authentication should throw`() {
        stubbing(connection) {
            on { open() } doThrow AuthenticationFailedException("Test")
        }

        folder.open()
    }

    @Test
    fun `open() should set message count from STAT response`() {
        folder.open()

        assertThat(folder.messageCount).isEqualTo(MESSAGE_COUNT)
    }

    @Test(expected = MessagingException::class)
    fun `open() with STAT command failing should throw`() {
        stubbing(connection) {
            on { executeSimpleCommand(STAT_COMMAND) } doThrow Pop3ErrorResponse("Test")
        }

        folder.open()
    }

    @Test
    fun `open() should open connection`() {
        folder.open()

        verify(store, times(1)).createConnection()
        verify(connection).open()
    }

    @Test
    fun `open() with connection already open should not create another connection`() {
        folder.open()

        folder.open()

        verify(store, times(1)).createConnection()
    }

    @Test
    fun `close() with closed folder should not throw`() {
        folder.close()
    }

    @Test
    fun `close() with open folder should not throw`() {
        folder.open()

        folder.close()
    }

    @Test
    fun `close() with open folder should send QUIT command`() {
        folder.open()

        folder.close()

        verify(connection).executeSimpleCommand(Pop3Commands.QUIT_COMMAND)
    }

    @Test
    fun `close() with exception when sending QUIT command should not throw`() {
        stubbing(connection) {
            on { executeSimpleCommand(Pop3Commands.QUIT_COMMAND) } doThrow Pop3ErrorResponse("Test")
        }
        folder.open()

        folder.close()
    }

    @Test
    fun `close() with open folder should close connection`() {
        folder.open()

        folder.close()

        verify(connection).close()
    }

    @Test
    fun `getMessages() should return list of messages on server`() {
        reply("1 $MESSAGE_SERVER_ID\r\n.\r\n")
        folder.open()

        val result = folder.getMessages(1, 1, messageRetrievalListener)

        assertThat(result).hasSize(1)
    }

    @Test(expected = MessagingException::class)
    fun `getMessages() with invalid set should throw`() {
        folder.open()

        folder.getMessages(2, 1, messageRetrievalListener)
    }

    @Test(expected = MessagingException::class)
    fun `getMessages() with IOException when reading line should throw`() {
        stubbing(connection) {
            on { inputStream } doReturn PeekableInputStream(object : InputStream() {
                override fun read(): Int = throw IOException("Test")
            })
        }
        folder.open()

        folder.getMessages(1, 1, messageRetrievalListener)
    }

    @Test
    fun `getMessage() with previously fetched message should return message`() {
        folder.open()
        val messageList = setupMessageFromServer()

        val message = folder.getMessage(MESSAGE_SERVER_ID)

        assertThat(message).isSameInstanceAs(messageList.first())
    }

    @Test
    fun `getMessage() without previously fetched message should return new message`() {
        folder.open()

        val message = folder.getMessage(MESSAGE_SERVER_ID)

        assertThat(message).isNotNull()
    }

    @Test
    fun `fetch() with ENVELOPE profile should set size of message`() {
        folder.open()
        val messageList = setupMessageFromServer()
        val fetchProfile = FetchProfile()
        fetchProfile.add(FetchProfile.Item.ENVELOPE)
        reply("1 100\r\n.\r\n")

        folder.fetch(messageList, fetchProfile, messageRetrievalListener, MAX_DOWNLOAD_SIZE)

        assertThat(messageList.first().size).isEqualTo(100)
    }

    @Test
    fun `fetch() with BODY profile should set content of message`() {
        val messageResponse =
            """
            From: <adam@example.org>
            To: <eva@example.org>
            Subject: Testmail
            MIME-Version: 1.0
            Content-type: text/plain
            Content-Transfer-Encoding: 7bit

            this is some test text.
            """.trimIndent().crlf().plus("\r\n.\r\n")
        folder.open()
        val messageList = setupMessageFromServer()
        val fetchProfile = FetchProfile()
        fetchProfile.add(FetchProfile.Item.BODY)
        reply(messageResponse)

        folder.fetch(messageList, fetchProfile, messageRetrievalListener, MAX_DOWNLOAD_SIZE)

        assertThat(messageList.first().body.writeToString()).isEqualTo("this is some test text.\r\n")
    }

    private fun setupMessageFromServer(): List<Pop3Message> {
        reply("1 $MESSAGE_SERVER_ID\r\n.\r\n")

        return folder.getMessages(1, 1, messageRetrievalListener)
    }

    private fun reply(wire: String) {
        stubbing(connection) {
            on { inputStream } doReturn PeekableInputStream(wire.byteInputStream(Charsets.ISO_8859_1), Pop3Wire.BODY_WINDOW)
        }
    }

    private fun Body.writeToString(): String {
        return ByteArrayOutputStream().also { outputStream ->
            writeTo(outputStream)
        }.toByteArray().decodeToString()
    }

    companion object {
        private const val MESSAGE_COUNT = 10
        private const val MESSAGE_SERVER_ID = "abcd"
        private const val MAX_DOWNLOAD_SIZE = -1
    }
}
