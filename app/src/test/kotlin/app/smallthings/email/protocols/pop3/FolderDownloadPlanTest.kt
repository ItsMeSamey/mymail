package app.smallthings.email.legacy.mail.store.pop3

import app.smallthings.email.legacy.backend.api.BackendFolder
import app.smallthings.email.legacy.backend.api.FolderDownloadPlan

import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.core.common.mail.LocalDownloadFlags
import app.smallthings.email.legacy.backend.imap.UidReverseComparator
import app.smallthings.email.legacy.mail.MessageDownloadState
import app.smallthings.email.legacy.mail.store.imap.ImapMessage
import assertk.assertThat
import assertk.assertions.isEqualTo
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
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
    fun imapLimitPreservesReturnedRowsAndStableUnsignedUidOrder() {
        val highest = ImapMessage("4294967295")
        val first = ImapMessage("10")
        val second = ImapMessage("010")
        val rows = mutableListOf(ImapMessage("2"), first, highest, second)
        assertThat(FolderDownloadPlan.newestImapFirst(rows, 3, false, UidReverseComparator()))
            .isEqualTo(listOf(highest, first, second))
    }
}
