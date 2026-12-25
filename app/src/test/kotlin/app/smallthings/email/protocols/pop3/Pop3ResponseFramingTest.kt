package app.smallthings.email.legacy.mail.store.pop3

import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.legacy.logging.Log
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ConnectionSecurity
import app.smallthings.email.legacy.mail.FetchProfile
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.mail.filter.PeekableInputStream
import app.smallthings.email.legacy.mail.internet.BinaryTempFileBody
import app.smallthings.email.legacy.mail.ssl.TrustedSocketFactory
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isSameInstanceAs
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.Socket
import net.thunderbird.components.core.logging.testing.TestLogger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.mockito.kotlin.stubbing
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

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
        whenever(connection.isTopNotAdvertised).thenReturn(true)
        whenever(connection.inputStream).thenReturn(
            PeekableInputStream(
                "1 synthetic-uid\r\n.\r\nSubject: fixture\r\n\r\n$incompleteBody".byteInputStream(), Pop3Wire.BODY_WINDOW,
            ),
        )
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
        val wire = "+OK body\r\n..first\r\nsecond\r\n.\r\n+OK next\r\n"
        for (width in 1..wire.length) {
            val source = PeekableInputStream(wire.byteInputStream(), width)
            assertEquals("+OK body", Pop3Wire.readLine(source))
            val message = Pop3ResponseInputStream(source)
            assertEquals(".first\r\nsecond\r\n", message.readBytes().decodeToString())
            assertEquals(-1, message.read())
            assertEquals("+OK next", Pop3Wire.readLine(source))
            assertEquals(-1, source.read())
        }
    }

    @Test
    fun truncatedOrMalformedTerminatorRemainsFailedAcrossBulkReads() {
        for (ending in listOf("", ".", ".\r", ".\rX\r\n.\r\n")) {
            val source = PeekableInputStream(("header\r\n" + ending).byteInputStream(), Pop3Wire.BODY_WINDOW)
            val message = Pop3ResponseInputStream(source)
            assertThrows(IOException::class.java) { message.readBytes() }
            assertThrows(IOException::class.java) { message.read() }
        }
    }

    @Test
    fun controlFramingPreservesLooseLineEndingsAndUnsignedLatin1() {
        val wire = "+O\rK \u0080\u00ff\u0000\n\r\n+OK second\r\n".toByteArray(Charsets.ISO_8859_1)
        for (width in 1..wire.size) {
            val source = PeekableInputStream(wire.inputStream(), width)
            assertEquals("+OK \u0080\u00ff\u0000", Pop3Wire.readLine(source))
            assertEquals("", Pop3Wire.readLine(source))
            assertEquals("+OK second", Pop3Wire.readLine(source))
            assertEquals(
                "End of stream reached while trying to read line.",
                assertThrows(IOException::class.java) { Pop3Wire.readLine(source) }.message,
            )
        }
        for (wireWithoutLf in listOf("\r", "partial", "partial\r", "\r\r")) {
            val source = PeekableInputStream(wireWithoutLf.byteInputStream())
            assertEquals(
                "Incomplete POP3 reply line",
                assertThrows(IOException::class.java) { Pop3Wire.readLine(source) }.message,
            )
        }
    }

    @Test
    fun listingPacketsPreserveLatin1PhysicalRowsAndNextReply() {
        val expected = "1 a\u0080\u00ff\u0000\n2\n\n"
        val wire = ("1 a\r\u0080\u00ff\u0000\r\n2\r\n\r\n\r.\r\r\n+OK next\r\n")
            .toByteArray(Charsets.ISO_8859_1)
        for (width in 1..wire.size) {
            val source = PeekableInputStream(wire.inputStream(), width)
            val listing = Pop3Wire.Listing()
            val n = listing.readPacket(source)
            assertTrue(listing.done)
            assertEquals(expected, String(listing.packet, 0, n, Charsets.ISO_8859_1))
            assertEquals("+OK next", Pop3Wire.readLine(source))
        }
    }

    @Test
    fun listingBatchCountsPhysicalRowsAndFinishesAnOversizedRow() {
        val first = "\r\n".repeat(64)
        val long = "1 " + "x".repeat(9_000)
        val source = PeekableInputStream(("$first$long\r\n2 last\r\n.\r\n+OK next\r\n").byteInputStream(), 31)
        val listing = Pop3Wire.Listing()
        val blank = listing.readPacket(source)
        assertEquals("\n".repeat(64), String(listing.packet, 0, blank, Charsets.ISO_8859_1))
        assertFalse(listing.done)
        val oversized = listing.readPacket(source)
        assertEquals("$long\n", String(listing.packet, 0, oversized, Charsets.ISO_8859_1))
        assertFalse(listing.done)
        val last = listing.readPacket(source)
        assertEquals("2 last\n", String(listing.packet, 0, last, Charsets.ISO_8859_1))
        assertTrue(listing.done)
        assertEquals("+OK next", Pop3Wire.readLine(source))
    }

    @Test
    fun controlLookaheadStaysSmallAndBodyUsesTheSharedBulkWindow() {
        val body = "x".repeat(2048) + "\r\n"
        val requested = mutableListOf<Int>()
        val wire = ("+OK body\r\n" + body + ".\r\n+OK next\r\n").toByteArray()
        val source = PeekableInputStream(
            object : ByteArrayInputStream(wire) {
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    requested.add(length)
                    return super.read(buffer, offset, length)
                }
            },
            Pop3Wire.BODY_WINDOW,
        )

        assertEquals("+OK body", Pop3Wire.readLine(source))
        assertEquals(listOf(1024), requested)
        assertEquals(body, Pop3ResponseInputStream(source).readBytes().decodeToString())
        assertEquals(listOf(1024, 4096), requested)
        assertEquals("+OK next", Pop3Wire.readLine(source))
        assertEquals(listOf(1024, 4096), requested)
    }
}

class Pop3StoreTest {
    private val trustedSocketFactory = mock<TrustedSocketFactory>()
    private val store: Pop3Store = Pop3Store(createServerSettings(), trustedSocketFactory)

    @Before
    fun setUp() {
        Log.logger = TestLogger()
    }

    @Test
    fun `getFolder() should return same instance every time`() {
        val folderOne = store.getFolder("TestFolder")
        val folderTwo = store.getFolder("TestFolder")

        assertThat(folderTwo).isSameInstanceAs(folderOne)
    }

    @Test
    fun `getFolder() should return folder with correct server ID`() {
        val folder = store.getFolder("TestFolder")

        assertThat(folder.serverId).isEqualTo("TestFolder")
    }

    @Test(expected = MessagingException::class)
    fun `checkSettings() with TrustedSocketFactory throwing should throw MessagingException`() {
        stubbing(trustedSocketFactory) {
            on { createSocket(null, HOST, 12345, null) } doThrow IOException()
        }

        store.checkSettings()
    }

    @Test(expected = MessagingException::class)
    fun `checkSettings() with UIDL command not supported should throw MessagingException`() {
        setupSocketWithResponse(
            INITIAL_RESPONSE +
                CAPA_RESPONSE +
                AUTH_PLAIN_AUTHENTICATED_RESPONSE +
                STAT_RESPONSE +
                UIDL_UNSUPPORTED_RESPONSE,
        )

        store.checkSettings()
    }

    @Test
    fun `checkSettings() with UIDL supported`() {
        setupSocketWithResponse(
            INITIAL_RESPONSE +
                CAPA_RESPONSE +
                AUTH_PLAIN_AUTHENTICATED_RESPONSE +
                STAT_RESPONSE +
                UIDL_SUPPORTED_RESPONSE,
        )

        store.checkSettings()
    }

    private fun createServerSettings(): ServerSettings {
        return ServerSettings(
            type = "pop3",
            host = HOST,
            port = 12345,
            connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
            authenticationType = AuthType.PLAIN,
            username = "user",
            password = "password",
            clientCertificateAlias = null,
        )
    }

    private fun setupSocketWithResponse(response: String): ByteArrayOutputStream {
        val outputStream = ByteArrayOutputStream()

        val socket = mock<Socket> {
            on { isConnected } doReturn true
            on { isClosed } doReturn false
            on { getOutputStream() } doReturn outputStream
            on { getInputStream() } doReturn response.byteInputStream()
        }

        stubbing(trustedSocketFactory) {
            on { createSocket(null, HOST, 12345, null) } doReturn socket
        }

        return outputStream
    }

    companion object {
        private const val HOST = "127.0.0.1"
        private const val INITIAL_RESPONSE = "+OK POP3 server greeting\r\n"

        private const val CAPA_RESPONSE = "+OK Listing of supported mechanisms follows\r\n" +
            "SASL PLAIN CRAM-MD5 EXTERNAL\r\n" +
            ".\r\n"

        private const val AUTH_PLAIN_AUTHENTICATED_RESPONSE = "+OK\r\n" + "+OK\r\n"

        private const val STAT_RESPONSE = "+OK 20 0\r\n"

        private const val UIDL_UNSUPPORTED_RESPONSE = "-ERR UIDL unsupported\r\n"
        private const val UIDL_SUPPORTED_RESPONSE = "+OK UIDL supported\r\n"
    }
}
