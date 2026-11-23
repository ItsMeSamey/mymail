package app.smallthings.email.compat.feature.account.setup.domain

import app.smallthings.email.compat.autodiscovery.api.ImapServerSettings
import app.smallthings.email.compat.autodiscovery.api.IncomingServerSettings
import app.smallthings.email.compat.autodiscovery.api.OutgoingServerSettings
import app.smallthings.email.compat.autodiscovery.api.SmtpServerSettings
import app.smallthings.email.compat.autodiscovery.demo.DemoServerSettings
import app.smallthings.email.compat.feature.account.common.domain.entity.toAuthType
import app.smallthings.email.compat.feature.account.common.domain.entity.toMailConnectionSecurity
import app.smallthings.email.compat.feature.account.setup.domain.entity.toAuthenticationType
import app.smallthings.email.compat.feature.account.setup.domain.entity.toConnectionSecurity
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings

fun IncomingServerSettings.toServerSettings(password: String?): ServerSettings {
    return when (this) {
        is ImapServerSettings -> this.toImapServerSettings(password)
        is DemoServerSettings -> this.serverSettings
        else -> throw IllegalArgumentException("Unknown server settings type: $this")
    }
}

private fun ImapServerSettings.toImapServerSettings(password: String?): ServerSettings {
    return ServerSettings(
        type = "imap",
        host = hostname.value,
        port = port.value,
        connectionSecurity = connectionSecurity.toConnectionSecurity().toMailConnectionSecurity(),
        authenticationType = authenticationTypes.first().toAuthenticationType().toAuthType(),
        username = username,
        password = password,
        clientCertificateAlias = null,
        extra = ImapStoreSettings.createExtra(
            autoDetectNamespace = true,
            pathPrefix = null,
            useCompression = true,
            sendClientInfo = true,
            clientIdPresetKey = null,
            clientIdCustomName = null,
            clientIdCustomVersion = null,
            clientIdOauthClientId = null,
            clientIdOauthRedirectUri = null,
        ),
    )
}

/**
 * Convert [OutgoingServerSettings] to [ServerSettings].
 *
 * @throws IllegalArgumentException if the server settings type is unknown.
 */
fun OutgoingServerSettings.toServerSettings(password: String?): ServerSettings {
    return when (this) {
        is SmtpServerSettings -> this.toSmtpServerSettings(password)
        is DemoServerSettings -> this.serverSettings
        else -> throw IllegalArgumentException("Unknown server settings type: $this")
    }
}

private fun SmtpServerSettings.toSmtpServerSettings(password: String?): ServerSettings {
    return ServerSettings(
        type = "smtp",
        host = hostname.value,
        port = port.value,
        connectionSecurity = connectionSecurity.toConnectionSecurity().toMailConnectionSecurity(),
        authenticationType = authenticationTypes.first().toAuthenticationType().toAuthType(),
        username = username,
        password = password,
        clientCertificateAlias = null,
        extra = emptyMap(),
    )
}
