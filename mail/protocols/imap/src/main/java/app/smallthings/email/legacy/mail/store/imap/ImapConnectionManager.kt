package app.smallthings.email.legacy.mail.store.imap

import app.smallthings.email.core.common.exception.MessagingException

internal interface ImapConnectionManager {
    @Throws(MessagingException::class)
    fun getConnection(): ImapConnection

    fun releaseConnection(connection: ImapConnection?)
}
