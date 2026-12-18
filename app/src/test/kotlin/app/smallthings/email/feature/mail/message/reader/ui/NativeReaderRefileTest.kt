package app.smallthings.email.feature.mail.message.reader.ui

import assertk.assertThat
import assertk.assertions.isEqualTo
import org.junit.Test

class NativeReaderRefileTest {
    @Test
    fun onlyAnAdmittedRowCanReachConfirmation() {
        fun spam(mask: Int, probe: Int) = NativeMessageCapability.effect(ReaderCommand.Spam, mask, false, true, probe)
        assertThat(spam(1, 1)).isEqualTo(ReaderCommand.Ignore)
        assertThat(spam(5, -1)).isEqualTo(ReaderCommand.CheckMove)
        assertThat(spam(5, 0)).isEqualTo(ReaderCommand.Unsynced)
        assertThat(spam(5, 1)).isEqualTo(ReaderCommand.ConfirmSpam)
        assertThat(NativeMessageCapability.effect(ReaderCommand.ToggleRead, 0, false, true)).isEqualTo(ReaderCommand.Unread)
        assertThat(NativeMessageCapability.effect(ReaderCommand.Reply, 0, false, true)).isEqualTo(ReaderCommand.ReplySheet)
    }

    @Test
    fun confirmationUsesTheLiveCapabilityWithoutRetargetingAnOldCommand() {
        fun allowed(confirmed: Long, folder: Long, live: Long?, move: Boolean): Boolean =
            NativeMessageCapability.canConfirmSpam(confirmed, folder, false, { live }, { move })
        val target = Long.MAX_VALUE
        assertThat(allowed(target, target - 1, target, true)).isEqualTo(true)
        assertThat(allowed(target, target, target, true)).isEqualTo(false)
        assertThat(allowed(target, 4, target, false)).isEqualTo(false)
        for (live in listOf(null, target - 1)) {
            assertThat(NativeMessageCapability.canConfirmSpam(target, 4, false, { live }, { error("reassigned folder") }))
                .isEqualTo(false)
        }
        for ((destination, outbox) in listOf(0L to false, -1L to false, target to true)) {
            assertThat(NativeMessageCapability.canConfirmSpam(destination, 4, outbox,
                { error("unavailable command") }, { error("unavailable command") })).isEqualTo(false)
        }
    }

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
