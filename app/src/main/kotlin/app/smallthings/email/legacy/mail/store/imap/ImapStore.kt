package app.smallthings.email.legacy.mail.store.imap

import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.mail.oauth.OAuth2TokenProvider
import app.smallthings.email.legacy.mail.ssl.TrustedSocketFactory
import app.smallthings.email.core.common.exception.MessagingException

interface ImapStore {
    /**
     * The IMAP prefix combined with the Path delimiter given by the server.
     */
    val combinedPrefix: String?

    @Throws(MessagingException::class)
    fun checkSettings()

    fun getFolder(name: String): ImapFolder

    @Throws(MessagingException::class)
    fun getFolders(): List<FolderListItem>

    fun closeAllConnections()

    fun fetchImapPrefix()

    companion object : ImapStoreFactory {
        override fun create(
            serverSettings: ServerSettings,
            config: ImapStoreConfig,
            trustedSocketFactory: TrustedSocketFactory,
            oauthTokenProvider: OAuth2TokenProvider?,
        ): ImapStore {
            return RealImapStore(serverSettings, config, trustedSocketFactory, oauthTokenProvider)
        }
    }
}
