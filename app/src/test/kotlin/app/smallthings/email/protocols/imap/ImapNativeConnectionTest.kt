package app.smallthings.email.legacy.mail.store.imap

import app.smallthings.email.core.common.exception.MessagingException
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

    @Test
    fun ordinaryBatchSendsPlannedCommandsAndCollectsResponses() {
        val ids = (1..5000).map { it * 2L }.toMutableSet().apply { add(3L) }
        val prefix = "UID COPY"
        val suffix = "\"Archive\""
        for ((capabilities, limit) in listOf(emptySet<String>() to 980, setOf("CONDSTORE") to 8172)) {
            val expected = ImapCommandSplitter.splitCommand(prefix, suffix, IdGrouper.groupIds(ids), limit)
            val codec = FolderNameCodec()
            val connection = connection(codec)
            val wire = ByteArrayOutputStream()
            val responses = expected.indices.joinToString("") { "$it OK completed\r\n" }
            connection.bind("open", true)
            connection.bind("capabilities", capabilities)
            connection.bind("imapOutputStream", wire)
            connection.bind("responseParser", ImapResponseParser(PeekableInputStream(responses.byteInputStream()), codec))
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
