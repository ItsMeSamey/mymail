package app.smallthings.email.compat.feature.widget.message.list

import kotlin.test.assertEquals
import org.junit.Test
import app.smallthings.email.legacy.ui.messagelist.item.InboxRow
import app.smallthings.email.legacy.ui.messagelist.item.hasRowRole

class MessageListWidgetRowContractTest {
    @Test
    fun launcherRowsKeepTheLegacyDisplayChoices() {
        val switches = listOf(false, true)
        val threadCounts = listOf(Int.MIN_VALUE, -1, 0, 1, 2, 99, Int.MAX_VALUE)
        for (senderFirst in switches) {
            for (read in switches) {
                for (attachments in switches) {
                    for (count in threadCounts) {
                        val row = widgetRowPlan(
                            senderAboveSubject = senderFirst,
                            isRead = read,
                            hasAttachments = attachments,
                            threadCount = count,
                            hasSubject = true,
                        )
                        val input = "senderFirst=$senderFirst, read=$read, attachments=$attachments, count=$count"
                        assertEquals(senderFirst, row.hasRowRole(InboxRow.SENDER_TITLE), "Sender position for $input")
                        assertEquals(!read, row.hasRowRole(InboxRow.BOLD), "Text emphasis for $input")
                        assertEquals(count > 1, row.hasRowRole(InboxRow.THREAD_COUNT), "Thread badge for $input")
                        assertEquals(attachments, row.hasRowRole(InboxRow.ATTACHMENT), "Attachment icon for $input")
                        assertEquals(false, row.hasRowRole(InboxRow.NO_SUBJECT), "Present subject for $input")
                        assertEquals(true, widgetRowPlan(senderFirst, read, attachments, count, false).hasRowRole(InboxRow.NO_SUBJECT),
                            "Missing subject for $input")
                    }
                }
            }
        }
    }
}
