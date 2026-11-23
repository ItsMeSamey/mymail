package app.smallthings.email.legacy.mail.store.imap

import app.smallthings.email.core.common.mail.Flag

internal interface InternalImapStore {
    val logLabel: String
    val config: ImapStoreConfig

    /**
     * The IMAP prefix combined with the Path delimiter given by the server.
     */
    val combinedPrefix: String?

    fun getPermanentFlagsIndex(): MutableSet<Flag>
}
