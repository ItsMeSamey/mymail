package app.smallthings.email.legacy.backend.pop3

import app.smallthings.email.legacy.mail.store.pop3.Pop3Store
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.core.common.mail.Flag

internal class CommandSetFlag(private val pop3Store: Pop3Store) {

    @Throws(MessagingException::class)
    fun setFlag(
        folderServerId: String,
        messageServerIds: List<String>,
        flag: Flag,
        newState: Boolean,
    ) {
        val folder = pop3Store.getFolder(folderServerId)
        if (!folder.isFlagSupported(flag)) {
            return
        }

        try {
            folder.open()

            val messages = messageServerIds.map { folder.getMessage(it) }
            if (messages.isEmpty()) {
                return
            }

            folder.setFlags(messages, setOf(flag), newState)
        } finally {
            folder.close()
        }
    }
}
