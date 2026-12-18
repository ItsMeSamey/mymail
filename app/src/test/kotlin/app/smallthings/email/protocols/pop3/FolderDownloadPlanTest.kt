package app.smallthings.email.legacy.mail.store.pop3

import app.smallthings.email.legacy.backend.api.BackendFolder
import app.smallthings.email.legacy.backend.api.FolderDownloadPlan

import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.core.common.mail.LocalDownloadFlags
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
