package app.smallthings.email.legacy.backend.imap

import app.smallthings.email.backend.MailBackend
import app.smallthings.email.backend.Receive
import app.smallthings.email.legacy.mail.store.imap.ImapFolder
import app.smallthings.email.legacy.mail.store.imap.ImapStore
import app.smallthings.email.legacy.mail.store.imap.OpenMode

/** Stable mail_backend::imap::fetch task numbers, not Android enum ordinals. */
internal object Selected {
    const val DOWNLOAD = 1
    const val SEARCH = 2
    const val FIND_DRAFT = 3
    const val PART = 4
    const val FIND = 5
    const val APPEND = 6
    const val DELETE_DRAFT = 7
    const val DELETE_ALL = 8
    const val FLAGS = 9
    const val MARK_ALL = 10
    const val EXPUNGE = 11
    const val DELETE = 12
}

// Keep one selection and one finally per operation, including failed opens.
// Transfer journals retain their separate two-mailbox acquisition order.
internal inline fun <T> ImapStore.selected(
    serverId: String, task: Int, expected: Long? = null, operation: ImapFolder.() -> T,
): T {
    val action = MailBackend.fetchStep(Receive.SELECT, task, if (expected != null) 1 else 0)
    val folder = getFolder(serverId)
    try {
        when (action) {
            1 -> folder.open(OpenMode.READ_ONLY)
            2 -> folder.open(OpenMode.READ_WRITE)
            3 -> {
                folder.open(OpenMode.READ_WRITE)
                folder.checkReplayUidValidity(expected)
            }
            else -> error("Invalid mailbox selection")
        }
        return folder.operation()
    } finally {
        folder.close()
    }
}
