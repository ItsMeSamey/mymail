package app.smallthings.email.legacy.mail.store.pop3

import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.core.common.mail.LocalDownloadFlags
import app.smallthings.email.legacy.backend.api.BackendFolder
import app.smallthings.email.legacy.backend.api.FolderDownloadPlan
import app.smallthings.email.legacy.logging.Log
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.AuthType.CRAM_MD5
import app.smallthings.email.legacy.mail.AuthType.EXTERNAL
import app.smallthings.email.legacy.mail.AuthType.PLAIN
import app.smallthings.email.legacy.mail.AuthenticationFailedException
import app.smallthings.email.legacy.mail.CertificateChainException
import app.smallthings.email.legacy.mail.CertificateValidationException
import app.smallthings.email.legacy.mail.ConnectionSecurity
import app.smallthings.email.legacy.mail.ConnectionSecurity.NONE
import app.smallthings.email.legacy.mail.ConnectionSecurity.SSL_TLS_REQUIRED
import app.smallthings.email.legacy.mail.ConnectionSecurity.STARTTLS_REQUIRED
import app.smallthings.email.legacy.mail.MessageDownloadState
import app.smallthings.email.legacy.mail.MissingCapabilityException
import app.smallthings.email.legacy.mail.filter.PeekableInputStream
import app.smallthings.email.legacy.mail.ssl.TrustedSocketFactory
import app.smallthings.email.legacy.mail.store.imap.ImapMessage
import app.smallthings.email.legacy.mail.testing.security.TestTrustedSocketFactory
import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.prop
import java.io.IOException
import java.security.NoSuchAlgorithmException
import javax.net.ssl.SSLException
import net.thunderbird.components.core.logging.testing.TestLogger
import okio.ByteString.Companion.encodeUtf8
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doCallRealMethod
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever

class FolderDownloadPlanTest {
    @Test
    fun popCachedSaveCanChangeLaterLocalState() {
        val local = mutableMapOf<String, Set<Flag>>()
        val folder = mock<BackendFolder>()
        whenever(folder.isMessagePresent(any())).thenAnswer { it.getArgument<String>(0) in local }
        whenever(folder.getMessageFlags(any())).thenAnswer { local.getValue(it.getArgument<String>(0)) }
        val cached = Pop3Message("A.001").apply { setFlag(Flag.X_DOWNLOADED_PARTIAL, true) }
        val second = Pop3Message("A.001")
        val unrelated = Pop3Message("a.001")
        val events = mutableListOf<String>()
        FolderDownloadPlan.pop3(
            listOf(cached, second, unrelated), folder,
            onFetch = { events.add("fetch ${it.uid}") },
            onRefresh = { events.add("refresh ${it.uid}") },
            onSave = { message, state ->
                assertThat(state).isEqualTo(MessageDownloadState.PARTIAL)
                events.add("save ${message.uid}")
                local[message.uid] = setOf(Flag.X_DOWNLOADED_PARTIAL)
                local["a.001"] = setOf(Flag.DELETED)
            },
        )
        assertThat(events).isEqualTo(listOf("save A.001", "refresh A.001"))
        verify(folder, never()).getDownloadFlags(any())
    }

    @Test
    fun batchKeepsOpaquePopUidsAndSkipsStoreReadsForRemoteDeletes() {
        val messages = List(40) { index -> Pop3Message(if (index % 2 == 0) "A.001" else "a.001") }
        messages[0].setFlag(Flag.DELETED, true)
        messages[3].setFlag(Flag.DELETED, true)
        val folder = mock<BackendFolder>()
        whenever(folder.getDownloadFlags(any())).thenAnswer {
            val ids = it.getArgument<List<String>>(0)
            assertThat(ids).isEqualTo(messages.filterNot { row -> row.isSet(Flag.DELETED) }.map { row -> row.uid })
            Array(ids.size) { index -> if (ids[index] == "a.001") LocalDownloadFlags.DELETED else null }
        }
        val fetch = mutableListOf<Pop3Message>()
        val refresh = mutableListOf<Pop3Message>()
        FolderDownloadPlan.pop3(messages, folder, fetch::add, refresh::add) { _, _ -> error("Unexpected save") }

        assertThat(fetch).isEqualTo(messages.filterIndexed { index, _ -> index > 0 && index % 2 == 0 })
        assertThat(refresh).isEqualTo(listOf(messages[0], messages[3]))
    }

    @Test
    fun imapCompatibilityOrderRetainsNullInvalidAndEqualUids() {
        val missing = ImapMessage("placeholder").apply { uid = null }
        val invalid = ImapMessage("not-a-uid")
        val overflow = ImapMessage("9223372036854775808")
        val negative = ImapMessage("-3")
        val first = ImapMessage("10")
        val second = ImapMessage("010")
        val aboveImap = ImapMessage("4294967296")
        val maximum = ImapMessage("9223372036854775807")
        val rows = listOf(missing, first, invalid, negative, second, maximum, overflow, aboveImap)

        val result = FolderDownloadPlan.newestImapFirst(rows)
        val expected = listOf(maximum, aboveImap, first, second, negative, missing, invalid, overflow)
        assertThat(result.size).isEqualTo(expected.size)
        for (i in expected.indices) assertThat(result[i] === expected[i]).isEqualTo(true)
        assertThat(rows.map { it.uid }).isEqualTo(
            listOf(null, "10", "not-a-uid", "-3", "010", "9223372036854775807", "9223372036854775808", "4294967296"),
        )
    }

    @Test
    fun imapCompatibilityOrderUsesTheExistingSignedAndUnicodeUidParser() {
        val rows = listOf("١٠", "0", "+10", "-3", "９", "٠", "11").map(::ImapMessage)
        val expected = listOf(rows[6], rows[0], rows[2], rows[4], rows[1], rows[5], rows[3])
        val result = FolderDownloadPlan.newestImapFirst(rows)
        assertThat(result.size).isEqualTo(expected.size)
        for (i in expected.indices) assertThat(result[i] === expected[i]).isEqualTo(true)
    }

    @Test
    fun imapAlreadyOrderedPrefixRetainsEqualRowsAndCallerOwnership() {
        val first = ImapMessage("4294967295")
        val second = ImapMessage("04294967295")
        val rows = listOf(first, second, ImapMessage("2147483648"), ImapMessage("2"))
        val limited = FolderDownloadPlan.newestImapFirst(rows, limit = 2)
        assertThat(limited.size).isEqualTo(2)
        assertThat(limited[0] === first).isEqualTo(true)
        assertThat(limited[1] === second).isEqualTo(true)
        assertThat(FolderDownloadPlan.newestImapFirst(rows) === rows).isEqualTo(true)
    }

    @Test
    fun parsedImapUidOrderPreservesSignedCompatibilityValues() {
        val uids = longArrayOf(0L, Long.MIN_VALUE, 9L, 4294967296L, -1L, 9L, Long.MAX_VALUE, 123L)
        FolderDownloadPlan.orderSearch(uids, 7)
        assertThat(uids.asList())
            .isEqualTo(listOf(Long.MAX_VALUE, 4294967296L, 9L, 9L, 0L, -1L, Long.MIN_VALUE, 123L))
    }

    @Test
    fun imapLimitPreservesReturnedRowsAndStableUnsignedUidOrder() {
        val highest = ImapMessage("4294967295")
        val first = ImapMessage("10")
        val second = ImapMessage("010")
        val rows = mutableListOf(ImapMessage("2"), first, highest, second)
        assertThat(FolderDownloadPlan.newestImapFirst(rows, limit = 3))
            .isEqualTo(listOf(highest, first, second))
    }
}

class Pop3ConnectionTest {
    private val socketFactory = TestTrustedSocketFactory

    @Before
    fun setUp() {
        Log.logger = TestLogger()
    }

    @Test
    fun protocolDiagnosticsOmitCredentialsAndReplyPayloads() {
        org.junit.Assert.assertEquals(
            "[authentication]", Pop3Connection.diagnosticCommand("AUTH synthetic-credential", true),
        )
        org.junit.Assert.assertEquals("RETR", Pop3Connection.diagnosticCommand("RETR 42", false))
        org.junit.Assert.assertEquals("continuation", Pop3Connection.diagnosticResponse("+ synthetic-auth-response"))
        org.junit.Assert.assertEquals("-ERR", Pop3Connection.diagnosticResponse("-ERR recipient@example.invalid"))
        val exception = Pop3ErrorResponse("-ERR recipient@example.invalid")
        org.junit.Assert.assertEquals("Negative POP3 reply", exception.message)
        org.junit.Assert.assertEquals("-ERR recipient@example.invalid", exception.responseText)
    }

    @Test
    fun `when TrustedSocketFactory throws wrapped CertificateChainException, open() should throw`() {
        val server = startTlsServer()
        val settings = server.createSettings(connectionSecurity = SSL_TLS_REQUIRED)
        val mockSocketFactory = mock<TrustedSocketFactory> {
            on { createSocket(null, settings.host, settings.port, null) } doThrow
                SSLException(CertificateChainException("irrelevant", arrayOf(), null))
        }

        assertFailure {
            createAndOpenPop3Connection(settings, mockSocketFactory)
        }.isInstanceOf<CertificateValidationException>()
    }

    @Test(expected = MessagingException::class)
    fun `when TrustedSocketFactory throws CertificateException, open() should throw MessagingException`() {
        val server = startTlsServer()
        val settings = server.createSettings(connectionSecurity = SSL_TLS_REQUIRED)
        val mockSocketFactory = mock<TrustedSocketFactory> {
            on { createSocket(null, settings.host, settings.port, null) } doThrow SSLException("")
        }

        createAndOpenPop3Connection(settings, mockSocketFactory)
    }

    @Test(expected = MessagingException::class)
    fun `when TrustedSocketFactory throws NoSuchAlgorithmException, open() should throw MessagingException`() {
        val server = startTlsServer()
        val settings = server.createSettings(connectionSecurity = SSL_TLS_REQUIRED)
        val mockSocketFactory = mock<TrustedSocketFactory> {
            on { createSocket(null, settings.host, settings.port, null) } doThrow NoSuchAlgorithmException()
        }

        createAndOpenPop3Connection(settings, mockSocketFactory)
    }

    @Test(expected = MessagingException::class)
    fun `when TrustedSocketFactory throws IOException, open() should throw MessagingException`() {
        val server = startTlsServer()
        val settings = server.createSettings(connectionSecurity = SSL_TLS_REQUIRED)
        val mockSocketFactory = mock<TrustedSocketFactory> {
            on { createSocket(null, settings.host, settings.port, null) } doThrow IOException()
        }

        createAndOpenPop3Connection(settings, mockSocketFactory)
    }

    @Test
    fun `open() with STLS capability unavailable should throw`() {
        val server = startServer {
            setupServerWithAuthenticationMethods("PLAIN")
        }
        val settings = server.createSettings(connectionSecurity = STARTTLS_REQUIRED)

        assertFailure {
            createAndOpenPop3Connection(settings)
        }.isInstanceOf<MissingCapabilityException>()
            .prop(MissingCapabilityException::capabilityName).isEqualTo("STLS")
    }

    @Test(expected = Pop3ErrorResponse::class)
    fun `open() with error response to STLS command should throw`() {
        val server = startServer {
            setupServerWithStartTlsAvailable()
            expect("STLS")
            output("-ERR Unavailable")
        }
        val settings = server.createSettings(connectionSecurity = STARTTLS_REQUIRED)

        createAndOpenPop3Connection(settings)
    }

    @Test
    fun `open() with STLS error response should not call createSocket() to upgrade to TLS`() {
        val server = startServer {
            setupServerWithStartTlsAvailable()
            expect("STLS")
            output("-ERR Unavailable")
        }
        val settings = server.createSettings(connectionSecurity = STARTTLS_REQUIRED)
        val mockSocketFactory = mock<TrustedSocketFactory>()

        try {
            createAndOpenPop3Connection(settings, mockSocketFactory)
        } catch (ignored: Exception) {
        }

        verifyNoInteractions(mockSocketFactory)
    }

    @Test(expected = MessagingException::class)
    fun `open() with StartTLS and TrustedSocketFactory throwing should throw`() {
        val server = startServer {
            setupServerWithStartTlsAvailable()
            expect("STLS")
            output("+OK Begin TLS negotiation")
        }
        val settings = server.createSettings(connectionSecurity = STARTTLS_REQUIRED)
        val mockSocketFactory = mock<TrustedSocketFactory> {
            on { createSocket(any(), eq(settings.host), eq(settings.port), eq(null)) } doThrow IOException()
        }

        createAndOpenPop3Connection(settings, mockSocketFactory)
    }

    @Test
    fun `open() with AUTH PLAIN`() {
        val server = startServer {
            setupServerWithAuthenticationMethods("PLAIN CRAM-MD5 EXTERNAL")
            expect("AUTH PLAIN")
            output("+OK")
            expect(AUTH_PLAIN_ARGUMENT)
            output("+OK")
        }
        val settings = server.createSettings(authType = PLAIN)

        createAndOpenPop3Connection(settings)

        server.verifyConnectionStillOpen()
        server.verifyInteractionCompleted()
    }

    @Test
    fun `open() with authentication error should throw`() {
        val server = startServer {
            setupServerWithAuthenticationMethods("PLAIN CRAM-MD5 EXTERNAL")
            expect("AUTH PLAIN")
            output("+OK")
            expect(AUTH_PLAIN_ARGUMENT)
            output("-ERR")
        }
        val settings = server.createSettings(authType = PLAIN)

        assertFailure {
            createAndOpenPop3Connection(settings)
        }.isInstanceOf<AuthenticationFailedException>()

        server.verifyInteractionCompleted()
    }

    @Test
    fun `open() with AuthType_PLAIN and no SASL PLAIN capability should use USER and PASS commands`() {
        val server = startServer {
            setupServerWithAuthenticationMethods("CRAM-MD5 EXTERNAL")
            expect("USER user")
            output("+OK")
            expect("PASS password")
            output("+OK")
        }
        val settings = server.createSettings(authType = PLAIN)

        createAndOpenPop3Connection(settings)

        server.verifyInteractionCompleted()
    }

    @Test
    fun `open() with authentication failure during fallback to USER and PASS commands should throw`() {
        val server = startServer {
            setupServerWithAuthenticationMethods("CRAM-MD5 EXTERNAL")
            expect("USER user")
            output("+OK")
            expect("PASS password")
            output("-ERR")
        }
        val settings = server.createSettings(authType = PLAIN)

        assertFailure {
            createAndOpenPop3Connection(settings)
        }.isInstanceOf<AuthenticationFailedException>()

        server.verifyInteractionCompleted()
    }

    @Test
    fun `open() with CRAM-MD5 authentication`() {
        val server = startServer {
            setupServerWithAuthenticationMethods("PLAIN CRAM-MD5 EXTERNAL")
            expect("AUTH CRAM-MD5")
            output("+ abcd")
            expect("dXNlciBhZGFhZTU2Zjk1NzAxZjQwNDQwZjhhMWU2YzY1ZjZmZg==")
            output("+OK")
        }
        val settings = server.createSettings(authType = CRAM_MD5)

        createAndOpenPop3Connection(settings)

        server.verifyConnectionStillOpen()
        server.verifyInteractionCompleted()
    }

    @Test
    fun `open() with authentication failure when using CRAM-MD5 should throw`() {
        val server = startServer {
            setupServerWithAuthenticationMethods("PLAIN CRAM-MD5 EXTERNAL")
            expect("AUTH CRAM-MD5")
            output("+ abcd")
            expect("dXNlciBhZGFhZTU2Zjk1NzAxZjQwNDQwZjhhMWU2YzY1ZjZmZg==")
            output("-ERR")
        }
        val settings = server.createSettings(authType = CRAM_MD5)

        assertFailure {
            createAndOpenPop3Connection(settings)
        }.isInstanceOf<AuthenticationFailedException>()

        server.verifyInteractionCompleted()
    }

    @Test
    fun `open() with CRAM-MD5 configured but missing capability should use APOP`() {
        val server = startServer {
            output("+OK abc<a>abcd")
            expect("CAPA")
            output("+OK Listing of supported mechanisms follows")
            output("SASL PLAIN EXTERNAL")
            output(".")
            expect("APOP user c8e8c560e385faaa6367d4145572b8ea")
            output("+OK")
        }
        val settings = server.createSettings(authType = CRAM_MD5)

        createAndOpenPop3Connection(settings)

        server.verifyConnectionStillOpen()
        server.verifyInteractionCompleted()
    }

    @Test
    fun `open() with authentication failure when using APOP should throw`() {
        val server = startServer {
            output("+OK abc<a>abcd")
            expect("CAPA")
            output("+OK Listing of supported mechanisms follows")
            output("SASL PLAIN EXTERNAL")
            output(".")
            expect("APOP user c8e8c560e385faaa6367d4145572b8ea")
            output("-ERR")
        }
        val settings = server.createSettings(authType = CRAM_MD5)

        assertFailure {
            createAndOpenPop3Connection(settings)
        }.isInstanceOf<AuthenticationFailedException>()

        server.verifyInteractionCompleted()
    }

    @Test
    fun `open() with AUTH EXTERNAL`() {
        val server = startServer {
            setupServerWithAuthenticationMethods("CRAM-MD5 EXTERNAL")
            expect("AUTH EXTERNAL dXNlcg==")
            output("+OK")
        }
        val settings = server.createSettings(authType = EXTERNAL)

        createAndOpenPop3Connection(settings)

        server.verifyConnectionStillOpen()
        server.verifyInteractionCompleted()
    }

    @Test
    fun `open() with AuthType_EXTERNAL configured but missing capability should throw`() {
        val server = startServer {
            setupServerWithAuthenticationMethods("PLAIN CRAM-MD5")
        }
        val settings = server.createSettings(authType = EXTERNAL)

        assertFailure {
            createAndOpenPop3Connection(settings)
        }.isInstanceOf<MissingCapabilityException>()
            .prop(MissingCapabilityException::capabilityName).isEqualTo("SASL EXTERNAL")

        server.verifyInteractionCompleted()
    }

    @Test
    fun `open() with authentication failure when using AUTH EXTERNAL should throw`() {
        val server = startServer {
            setupServerWithAuthenticationMethods("PLAIN CRAM-MD5 EXTERNAL")
            expect("AUTH EXTERNAL dXNlcg==")
            output("-ERR Invalid certificate")
        }
        val settings = server.createSettings(authType = EXTERNAL)

        assertFailure {
            createAndOpenPop3Connection(settings)
        }.isInstanceOf<AuthenticationFailedException>()

        server.verifyInteractionCompleted()
    }

    @Test
    fun `open() with StartTLS and AUTH PLAIN`() {
        val server = startServer {
            setupServerWithStartTlsAvailable()
            expect("STLS")
            output("+OK Begin TLS negotiation")
            startTls()
            expect("CAPA")
            output("+OK Listing of supported mechanisms follows")
            output("SASL PLAIN")
            output(".")
            expect("AUTH PLAIN")
            output("+OK")
            expect(AUTH_PLAIN_ARGUMENT)
            output("+OK")
        }
        val settings = server.createSettings(authType = PLAIN, connectionSecurity = STARTTLS_REQUIRED)

        createAndOpenPop3Connection(settings)

        server.verifyConnectionStillOpen()
        server.verifyInteractionCompleted()
    }

    private fun createAndOpenPop3Connection(
        settings: Pop3Settings,
        trustedSocketFactory: TrustedSocketFactory = socketFactory,
    ) {
        val connection = Pop3Connection(settings, trustedSocketFactory)
        connection.open()
    }

    private fun MockPop3Server.setupServerWithAuthenticationMethods(authenticationMethods: String) {
        output("+OK POP3 server greeting")
        expect("CAPA")
        output("+OK Listing of supported mechanisms follows")
        output("SASL $authenticationMethods")
        output(".")
    }

    private fun MockPop3Server.setupServerWithStartTlsAvailable() {
        output("+OK POP3 server greeting")
        expect("CAPA")
        output("+OK Listing of supported mechanisms follows")
        output("STLS")
        output("SASL PLAIN")
        output(".")
    }

    private fun startTlsServer(): MockPop3Server {
        // MockPop3Server doesn't actually support implicit TLS. However, all tests using this method will encounter
        // an exception before sending the first command to the server.
        return startServer { }
    }

    private fun MockPop3Server.createSettings(
        authType: AuthType = PLAIN,
        connectionSecurity: ConnectionSecurity = NONE,
    ): Pop3Settings {
        return SimplePop3Settings().apply {
            username = USERNAME
            password = PASSWORD
            this.authType = authType
            host = this@createSettings.host
            port = this@createSettings.port
            this.connectionSecurity = connectionSecurity
        }
    }

    private fun startServer(block: MockPop3Server.() -> Unit): MockPop3Server {
        return MockPop3Server().apply(block).apply { start() }
    }

    companion object {
        private const val USERNAME = "user"
        private const val PASSWORD = "password"

        private val AUTH_PLAIN_ARGUMENT = "\u0000$USERNAME\u0000$PASSWORD".encodeUtf8().base64()
    }
}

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
