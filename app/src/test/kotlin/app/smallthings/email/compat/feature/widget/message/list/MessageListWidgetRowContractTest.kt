package app.smallthings.email.compat.feature.widget.message.list

import kotlin.test.assertEquals
import org.junit.Test
import org.smallthingz.ui.NativeInboxRow

class MessageListWidgetRowContractTest {
    @Test
    fun launcherRowsKeepTheLegacyDisplayChoices() {
        System.getProperty("mail.inbox.native.required")?.let { required ->
            assertEquals(required.toBooleanStrict(), NativeInboxRow.isAvailable(), "Inbox row native capability")
        }
        val switches = listOf(false, true)
        val threadCounts = listOf(Int.MIN_VALUE, -1, 0, 1, 2, 99, Int.MAX_VALUE)
        for (senderFirst in switches) {
            for (read in switches) {
                for (attachments in switches) {
                    for (count in threadCounts) {
                        val row = WidgetRowPresentation.project(
                            senderAboveSubject = senderFirst,
                            isRead = read,
                            hasAttachments = attachments,
                            threadCount = count,
                            hasSubject = true,
                        )
                        val input = "senderFirst=$senderFirst, read=$read, attachments=$attachments, count=$count"
                        assertEquals(senderFirst, row.senderFirst, "Sender position for $input")
                        assertEquals(!read, row.bold, "Text emphasis for $input")
                        assertEquals(count > 1, row.showThreadCount, "Thread badge for $input")
                        assertEquals(attachments, row.showAttachment, "Attachment icon for $input")
                        assertEquals(false, row.noSubject, "Present subject for $input")
                        assertEquals(true, WidgetRowPresentation.project(senderFirst, read, attachments, count, false).noSubject,
                            "Missing subject for $input")
                    }
                }
            }
        }
    }
}
