package app.smallthings.email.legacy.backend.imap

import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.legacy.backend.api.ImapTransferJournal
import app.smallthings.email.legacy.backend.api.PendingMailboxChanged
import app.smallthings.email.legacy.mail.store.imap.ImapFolder
import app.smallthings.email.legacy.mail.store.imap.ImapMessage
import app.smallthings.email.legacy.mail.store.imap.ImapMoveReceipt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class CopyMoveJournalTest {
    private fun events(receipt: ImapMoveReceipt?, copy: Boolean, markRead: Boolean, uidPlus: Boolean = true): List<String> {
        app.smallthings.email.legacy.logging.Log.logger = net.thunderbird.components.core.logging.testing.TestLogger()
        val events = mutableListOf<String>()
        val source = object : TestImapFolder("source") {
            override val supportsUidPlus = uidPlus
            override fun setFlags(messages: List<ImapMessage>, flags: Set<Flag>, value: Boolean) {
                events += "source flags"
            }
            override fun moveWithReceipt(messages: List<ImapMessage>, folder: ImapFolder): ImapMoveReceipt? {
                events += "MOVE"
                return receipt
            }
            override fun copyWithReceipt(messages: List<ImapMessage>, folder: ImapFolder): ImapMoveReceipt? {
                events += "COPY"
                return receipt
            }
        }.apply { setUidValidity(11L) }
        val target = object : TestImapFolder("target") {
            override fun setFlags(messages: List<ImapMessage>, flags: Set<Flag>, value: Boolean) {
                events += "target flags " + messages.joinToString { it.uid }
            }
        }.apply { setUidValidity(22L) }
        val store = TestImapStore().apply { addFolder(source); addFolder(target) }
        val journal = object : ImapTransferJournal {
            override fun submitting() { events += "submitting" }
            override fun acknowledged(uidValidity: Long?, mapping: Map<String, String>, withoutUidMap: Boolean) {
                events += "ack $uidValidity $mapping $withoutUidMap"
            }
            override fun acknowledgedWithoutFlagTarget() { events += "accepted with no flag target" }
        }
        runCatching {
            CommandMoveOrCopyMessages(store).moveOrCopyMessages("source", "target", listOf("4", "7"), copy, 11L, markRead, journal)
        }.exceptionOrNull()?.let {
            assertIs<PendingMailboxChanged>(it)
            events += "held"
        }
        return events
    }

    @Test fun taggedSuccessCanOmitDestinationIdsForCopyAndMove() {
        assertEquals(listOf("submitting", "COPY", "ack null {} true"), events(null, true, false))
        assertEquals(listOf("submitting", "MOVE", "ack null {} true"), events(null, false, false))
        assertEquals(listOf("submitting", "MOVE", "accepted with no flag target", "held"), events(null, false, true))
        assertEquals(listOf("source flags", "submitting", "MOVE", "ack null {} true"), events(null, false, true, false))
    }

    @Test fun requestedDestinationFlagsRequireCompleteScopedMapping() {
        val complete = ImapMoveReceipt(22L, mapOf("4" to "101", "7" to "103"))
        val partial = ImapMoveReceipt(22L, mapOf("4" to "101"))
        assertEquals(listOf("submitting", "MOVE", "ack 22 {4=101, 7=103} false", "target flags 101, 103"),
            events(complete, false, true))
        assertEquals(listOf("submitting", "MOVE", "ack 22 {4=101} false", "held"), events(partial, false, true))
        assertEquals(listOf("submitting", "COPY", "ack null {} false", "held"), events(ImapMoveReceipt.unusable, true, false))
    }
}
