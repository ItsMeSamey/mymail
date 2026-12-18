package app.smallthings.email.legacy.mail.store.imap

import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ConnectionSecurity
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.mail.ssl.TrustedSocketFactory
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.lang.reflect.Proxy
import java.nio.charset.MalformedInputException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ImapNativeConnectionTest {
    // A primed connection exercises the real encoder, command tags and response
    // parser on memory streams. Any attempt to resolve a host fails the test.
    private inline fun <reified T> unused(): T = Proxy.newProxyInstance(
        T::class.java.classLoader, arrayOf(T::class.java),
    ) { _, method, _ -> error("Unexpected transport call: ${method.name}") } as T

    private fun connection() = RealImapConnection(
        unused<ImapSettings>(), unused<TrustedSocketFactory>(), null, 1,
        resolveHost = { error("Unexpected DNS lookup") },
    )

    private fun RealImapConnection.bind(name: String, value: Any) {
        javaClass.getDeclaredField(name).apply { isAccessible = true }.set(this, value)
    }

    private fun memoryConnection(
        responses: String, wire: ByteArrayOutputStream, capabilities: Set<String> = emptySet(), utf8: Boolean = false,
    ) = connection().prime(responses, wire, capabilities, utf8)

    private fun RealImapConnection.prime(
        responses: String, wire: ByteArrayOutputStream, capabilities: Set<String> = emptySet(), utf8: Boolean = false,
    ): RealImapConnection = apply {
        val negotiation = if (utf8) "* ENABLED UTF8=ACCEPT\r\n0 OK enabled\r\n" else ""
        bind("resolveHost", { _: String -> error("Unexpected DNS lookup") })
        bind("open", true)
        bind("capabilities", if (utf8) capabilities + Capabilities.ENABLE else capabilities)
        javaClass.getDeclaredMethod("setUpStreamsAndParser", InputStream::class.java, OutputStream::class.java)
            .apply { isAccessible = true }.invoke(this, (negotiation + responses).byteInputStream(), wire)
        if (utf8) {
            // Run the ordinary post-authentication negotiation on the memory stream.
            javaClass.getDeclaredMethod("enableCapabilitiesIfSupported").apply { isAccessible = true }.invoke(this)
        }
    }

    private fun memoryStore(
        prefix: String? = null, subscribed: Boolean = false, next: (() -> RealImapConnection) -> ImapConnection,
    ): RealImapStore {
        val settings = ServerSettings(
            type = "imap", host = "imap.example.invalid", port = 993, connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
            authenticationType = AuthType.PLAIN, username = "fixture", password = null, clientCertificateAlias = null,
            extra = ImapStoreSettings.createExtra(autoDetectNamespace = prefix == null, pathPrefix = prefix),
        )
        val config = object : ImapStoreConfig by unused<ImapStoreConfig>() {
            override fun isSubscribedFoldersOnly() = subscribed
        }
        return object : RealImapStore(settings, config, unused<TrustedSocketFactory>(), null) {
            override fun createImapConnection(): ImapConnection = next { super.createImapConnection() as RealImapConnection }
        }
    }

    private fun folderNames(
        responses: String, commands: String, prefix: String? = null, subscribed: Boolean = false, utf8: Boolean = false,
    ): List<Pair<String, String>> {
        val wire = ByteArrayOutputStream()
        val connection = memoryConnection(responses, wire, utf8 = utf8)
        val folders = memoryStore(prefix, subscribed) { connection }.getFolders()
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
        val responses = "* LIST () \"/\" \"Ops &AMk-\"\r\n* LIST () \"/\" \"Ops É\"\r\n1 OK listed\r\n"
        val folders = folderNames(responses, "0 ENABLE UTF8=ACCEPT\r\n1 LIST \"\" \"*\"\r\n", utf8 = true)
        assertEquals(listOf("INBOX" to "INBOX", "Ops &AMk-" to "Ops &AMk-", "Ops É" to "Ops É"), folders)
    }

    @Test
    fun selectedSessionsUseTheirOwnModeEvenWhenCopyingToEachOther() {
        val legacyWire = ByteArrayOutputStream()
        val utf8Wire = ByteArrayOutputStream()
        val legacy = memoryConnection(
            "* 1 EXISTS\r\n0 OK selected\r\n1 OK copied\r\n2 OK moved\r\n+ send literal\r\n3 OK [APPENDUID 1 8] appended\r\n", legacyWire, setOf(Capabilities.MOVE),
        )
        // The second session negotiates only once the legacy source has already been selected.
        var opens = 0
        lateinit var modern: RealImapConnection
        val store = memoryStore(prefix = "É/") {
            when (++opens) {
                1 -> legacy
                2 -> memoryConnection("* 1 EXISTS\r\n1 OK selected\r\n2 OK copied\r\n", utf8Wire, utf8 = true)
                    .also { modern = it }
                else -> error("Unexpected extra connection")
            }
        }
        val source = store.getFolder("É/A&")
        val destination = store.getFolder("É/B&")
        source.open(OpenMode.READ_WRITE)
        destination.open(OpenMode.READ_WRITE)
        val messages = listOf(ImapMessage("7"))
        source.copyMessages(messages, destination)
        source.moveMessages(messages, destination)
        destination.copyMessages(messages, source)
        assertEquals(mapOf("7" to "8"), source.appendMessages(messages))

        assertEquals("0 SELECT \"&AMk-/A&-\"\r\n1 UID COPY 7 \"&AMk-/B&-\"\r\n2 UID MOVE 7 \"&AMk-/B&-\"\r\n" +
            "3 APPEND \"&AMk-/A&-\" () {2}\r\n\r\n\r\n",
            legacyWire.toString("UTF-8"))
        assertEquals("0 ENABLE UTF8=ACCEPT\r\n1 SELECT \"É/B&\"\r\n2 UID COPY 7 \"É/A&\"\r\n", utf8Wire.toString("UTF-8"))
        modern.close()
        assertEquals(false, modern.isUtf8AcceptCapable)
        assertThrows(IllegalStateException::class.java) { modern.open() }
    }

    @Test
    fun discoveredNamespaceIsLogicalAcrossLegacyAndUtf8Listings() {
        val namespaceWire = ByteArrayOutputStream()
        val legacyWire = ByteArrayOutputStream()
        val utf8Wire = ByteArrayOutputStream()
        val sessions = listOf(
            memoryConnection("* NAMESPACE ((\"&AMk-/\" \"/\")) NIL NIL\r\n0 OK namespace\r\n", namespaceWire, setOf(Capabilities.NAMESPACE)),
            memoryConnection("* LIST () \"/\" \"&AMk-/Ops &-AMk-\"\r\n0 OK listed\r\n", legacyWire),
            memoryConnection("* LIST () \"/\" \"É/Ops &AMk-\"\r\n1 OK listed\r\n", utf8Wire, utf8 = true),
        ).iterator()
        val store = memoryStore { sessions.next() }
        store.fetchImapPrefix()
        assertEquals("É/", store.combinedPrefix)
        val expected = listOf("INBOX" to "INBOX", "É/Ops &AMk-" to "Ops &AMk-")
        repeat(2) { assertEquals(expected, store.getFolders().map { it.serverId to it.name }) }
        assertEquals("0 NAMESPACE\r\n", namespaceWire.toString("UTF-8"))
        assertEquals("0 LIST \"\" \"&AMk-/*\"\r\n", legacyWire.toString("UTF-8"))
        assertEquals("0 ENABLE UTF8=ACCEPT\r\n1 LIST \"\" \"É/*\"\r\n", utf8Wire.toString("UTF-8"))
    }

    @Test
    fun unselectedCommandsUseOnlyTheirIssuingSession() {
        val wire = ByteArrayOutputStream()
        val session = memoryConnection(
            "1 OK status\r\n2 OK created\r\n* 1 EXISTS\r\n3 OK [READ-ONLY] examined\r\n", wire, utf8 = true,
        )
        var borrowed = 0
        val store = memoryStore(prefix = "É/") { borrowed++; session }
        val folder = store.getFolder("A&")
        assertEquals(true, folder.exists())
        var admissions = 0
        assertEquals(true, folder.create(FolderType.REGULAR) { admissions++ })
        folder.open(OpenMode.READ_ONLY)
        assertEquals(1, admissions)
        assertEquals(3, borrowed)
        assertEquals("0 ENABLE UTF8=ACCEPT\r\n1 STATUS \"É/A&\" (UIDVALIDITY)\r\n" +
            "2 CREATE \"É/A&\"\r\n3 EXAMINE \"É/A&\"\r\n", wire.toString("UTF-8"))
    }

    @Test
    fun malformedLegacyNamespaceDoesNotPublishADifferentPrefix() {
        val wire = ByteArrayOutputStream()
        val session = memoryConnection(
            "* NAMESPACE ((\"Bad&/\" \"/\")) NIL NIL\r\n0 OK namespace\r\n", wire, setOf(Capabilities.NAMESPACE),
        )
        val store = memoryStore { session }
        assertThrows(MalformedInputException::class.java) { store.fetchImapPrefix() }
        assertEquals(null, store.combinedPrefix)
        assertEquals("0 NAMESPACE\r\n", wire.toString("UTF-8"))
    }

    @Test
    fun enablingUtf8OnOneStoreConnectionDoesNotChangeAnEarlierParser() {
        val legacyWire = ByteArrayOutputStream()
        val modernWire = ByteArrayOutputStream()
        var opened = 0
        val store = memoryStore { create ->
            when (++opened) {
                1 -> create().prime("* LIST () \"/\" \"Ops &-AMk-\"\r\n0 OK listed\r\n", legacyWire)
                2 -> create().prime("* LIST () \"/\" \"Ops &AMk-\"\r\n1 OK listed\r\n", modernWire, utf8 = true)
                else -> error("Unexpected extra connection")
            }
        }
        val legacy = store.createImapConnection()
        val modern = store.createImapConnection()
        val command = """LIST "" "*""""
        for (session in listOf(legacy, modern)) {
            assertEquals("Ops &AMk-", ListResponse.parseList(session.executeSimpleCommand(command)).single().name)
        }
        assertEquals("0 $command\r\n", legacyWire.toString("UTF-8"))
        assertEquals("0 ENABLE UTF8=ACCEPT\r\n1 $command\r\n", modernWire.toString("UTF-8"))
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
        val connection = connection()
        for (ids in listOf(emptySet(), setOf(-1L, 0L))) {
            assertThrows(IllegalArgumentException::class.java) {
                connection.executeCommandWithIdSet("UID SEARCH UID", "", ids)
            }
        }
    }
}
