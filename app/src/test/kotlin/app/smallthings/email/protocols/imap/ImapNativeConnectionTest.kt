package app.smallthings.email.legacy.mail.store.imap

import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ConnectionSecurity
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.mail.filter.PeekableInputStream
import app.smallthings.email.legacy.mail.ssl.TrustedSocketFactory
import java.io.ByteArrayOutputStream
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ImapNativeConnectionTest {
    // A primed connection exercises the real encoder, command tags and response
    // parser on memory streams. Any attempt to resolve a host fails the test.
    private inline fun <reified T> unused(): T = Proxy.newProxyInstance(
        T::class.java.classLoader, arrayOf(T::class.java),
    ) { _, method, _ -> error("Unexpected transport call: ${method.name}") } as T

    private fun connection(codec: FolderNameCodec) = RealImapConnection(
        unused<ImapSettings>(), unused<TrustedSocketFactory>(), null, codec, 1,
        resolveHost = { error("Unexpected DNS lookup") },
    )

    private fun RealImapConnection.bind(name: String, value: Any) {
        javaClass.getDeclaredField(name).apply { isAccessible = true }.set(this, value)
    }

    private fun memoryConnection(
        responses: String, wire: ByteArrayOutputStream, capabilities: Set<String> = emptySet(), utf8: Boolean = false,
    ): RealImapConnection {
        val codec = FolderNameCodec()
        val parser = ImapResponseParser(PeekableInputStream(responses.byteInputStream()), codec)
        parser.setUtf8Accepted(utf8)
        return connection(codec).apply {
            bind("open", true)
            bind("capabilities", capabilities)
            bind("imapOutputStream", wire)
            bind("responseParser", parser)
        }
    }

    private fun folderNames(
        responses: String, commands: String, prefix: String? = null, subscribed: Boolean = false, utf8: Boolean = false,
    ): List<Pair<String, String>> {
        val wire = ByteArrayOutputStream()
        val connection = memoryConnection(responses, wire, utf8 = utf8)
        val settings = ServerSettings(
            type = "imap", host = "imap.example.invalid", port = 993, connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
            authenticationType = AuthType.PLAIN, username = "fixture", password = null, clientCertificateAlias = null,
            extra = ImapStoreSettings.createExtra(autoDetectNamespace = prefix == null, pathPrefix = prefix),
        )
        val config = object : ImapStoreConfig by unused<ImapStoreConfig>() {
            override fun isSubscribedFoldersOnly() = subscribed
        }
        val store = object : RealImapStore(settings, config, unused<TrustedSocketFactory>(), null) {
            override fun createImapConnection(): ImapConnection = connection
        }
        val folders = store.getFolders()
        assertEquals(commands, wire.toString("UTF-8"))
        return folders.map { it.serverId to it.name }
    }

    @Test
    fun subscribedFolderNamesAreDecodedOnceBeforeStrippingTheDisplayPrefix() {
        val responses = listOf(
            """* LIST () "/" "Root/Team/Ops &-AMk-"""",
            """* LIST () "/" "Root/Team/Ops &AMk-"""",
            """* LIST () "/" "Root/Team/Not subscribed"""",
            "0 OK listed",
            """* LSUB () "/" "Root/Team/Ops &-AMk-"""",
            """* LSUB () "/" "Root/Team/Ops &AMk-"""",
            "1 OK subscribed",
        ).joinToString("\r\n", postfix = "\r\n")
        val folders = folderNames(
            responses, "0 LIST \"\" \"Root/Team/*\"\r\n1 LSUB \"\" \"Root/Team/*\"\r\n",
            prefix = "Root/Team/", subscribed = true,
        )
        assertEquals(listOf("INBOX" to "INBOX", "Root/Team/Ops &AMk-" to "Ops &AMk-", "Root/Team/Ops É" to "Ops É"), folders)
    }

    @Test
    fun negotiatedUtf8ListNamesKeepLiteralModifiedUtf7Spellings() {
        val responses = "* LIST () \"/\" \"Ops &AMk-\"\r\n* LIST () \"/\" \"Ops É\"\r\n0 OK listed\r\n"
        val folders = folderNames(responses, "0 LIST \"\" \"*\"\r\n", utf8 = true)
        assertEquals(listOf("INBOX" to "INBOX", "Ops &AMk-" to "Ops &AMk-", "Ops É" to "Ops É"), folders)
    }

    @Test
    fun ordinaryBatchSendsPlannedCommandsAndCollectsResponses() {
        val ids = (1..5000).map { it * 2L }.toMutableSet().apply { add(3L) }
        val prefix = "UID COPY"
        val suffix = "\"Archive\""
        for ((capabilities, limit) in listOf(emptySet<String>() to 980, setOf("CONDSTORE") to 8172)) {
            val expected = ImapCommandSplitter.splitCommand(prefix, suffix, IdGrouper.groupIds(ids), limit)
            val wire = ByteArrayOutputStream()
            val responses = expected.indices.joinToString("") { "$it OK completed\r\n" }
            val connection = memoryConnection(responses, wire, capabilities)
            val result = connection.executeCommandWithIdSet(prefix, suffix, ids)
            assertEquals(expected.size, result.size)
            assertEquals(expected.mapIndexed { index, cmd -> "$index $cmd\r\n" }.joinToString(""), wire.toString("UTF-8"))
            val bytesSent = wire.size()
            assertThrows(MessagingException::class.java) {
                connection.executeCommandWithIdSet(prefix, "x".repeat(limit - 13), setOf(1, Long.MAX_VALUE))
            }
            assertEquals(bytesSent, wire.size())
        }
    }

    @Test
    fun invalidInputFailsBeforeOpeningAConnection() {
        val connection = connection(FolderNameCodec())
        for (ids in listOf(emptySet(), setOf(-1L, 0L))) {
            assertThrows(IllegalArgumentException::class.java) {
                connection.executeCommandWithIdSet("UID SEARCH UID", "", ids)
            }
        }
    }
}
