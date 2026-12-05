package app.smallthings.email.feature.mail.message.reader.ui

import assertk.assertThat
import assertk.assertions.isEqualTo
import org.junit.Test

class NativeReaderRefileTest {
    @Test
    fun unloadedAndOutboxReadersDoNotQueryAnAccountOrFolder() {
        for ((loaded, outbox) in listOf(false to false, false to true, true to true)) {
            val blocked = NativeMessageCapability.forReader(
                loaded, outbox,
                supportsMove = { error("queried move capability") },
                supportsCopy = { error("queried copy capability") },
                archiveFolder = { error("queried archive folder") },
                spamFolder = { error("queried spam folder") },
                currentFolder = { error("queried message folder") },
            )
            assertThat(blocked).isEqualTo(ReaderRefileActions(0))
        }
    }
}
