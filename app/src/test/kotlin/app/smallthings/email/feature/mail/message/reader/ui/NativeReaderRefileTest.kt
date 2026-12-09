package app.smallthings.email.feature.mail.message.reader.ui

import assertk.assertThat
import assertk.assertions.isEqualTo
import org.junit.Test

class NativeReaderRefileTest {
    @Test
    fun anEarlierMenuDoesNotGrantActionsForChangedCapabilitiesOrDestinations() {
        val current = Long.MIN_VALUE
        var move = true
        var copy = true
        var archive = Long.MAX_VALUE
        var spam: Long? = 0L
        fun actions() = NativeMessageCapability.forReader(
            true, false, { move }, { copy }, { archive }, { spam }, { current },
        )
        val painted = actions()
        assertThat(painted).isEqualTo(ReaderRefileActions(15))
        archive = current
        spam = null
        copy = false
        assertThat(actions()).isEqualTo(ReaderRefileActions(1))
        move = false
        copy = true
        assertThat(actions()).isEqualTo(ReaderRefileActions(8))
        assertThat(painted).isEqualTo(ReaderRefileActions(15))
    }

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
