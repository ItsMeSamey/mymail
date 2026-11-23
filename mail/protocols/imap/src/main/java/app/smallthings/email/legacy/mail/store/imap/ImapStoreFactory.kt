package app.smallthings.email.legacy.mail.store.imap

import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.mail.oauth.OAuth2TokenProvider
import app.smallthings.email.legacy.mail.ssl.TrustedSocketFactory

fun interface ImapStoreFactory {
    fun create(
        serverSettings: ServerSettings,
        config: ImapStoreConfig,
        trustedSocketFactory: TrustedSocketFactory,
        oauthTokenProvider: OAuth2TokenProvider?,
    ): ImapStore
}
