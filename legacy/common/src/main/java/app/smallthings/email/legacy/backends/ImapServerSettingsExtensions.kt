package app.smallthings.email.legacy.backends

import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.autoDetectNamespace
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.pathPrefix
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.clientIdPresetKey
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.clientIdCustomName
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.clientIdCustomVersion
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.clientIdOauthClientId
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.clientIdOauthRedirectUri
import app.smallthings.email.core.android.account.LegacyAccount

fun LegacyAccount.toImapServerSettings(): ServerSettings {
    val serverSettings = incomingServerSettings
    return serverSettings.copy(
        extra = ImapStoreSettings.createExtra(
            autoDetectNamespace = serverSettings.autoDetectNamespace,
            pathPrefix = serverSettings.pathPrefix,
            useCompression = useCompression,
            sendClientInfo = isSendClientInfoEnabled,
            clientIdPresetKey = serverSettings.clientIdPresetKey,
            clientIdCustomName = serverSettings.clientIdCustomName,
            clientIdCustomVersion = serverSettings.clientIdCustomVersion,
            clientIdOauthClientId = serverSettings.clientIdOauthClientId,
            clientIdOauthRedirectUri = serverSettings.clientIdOauthRedirectUri,
        ),
    )
}
