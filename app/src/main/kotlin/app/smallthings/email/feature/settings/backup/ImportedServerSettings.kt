package app.smallthings.email.legacy.preferences

import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ConnectionSecurity
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.preferences.ServerSettingsDescriptions.AUTHENTICATION_TYPE
import app.smallthings.email.legacy.preferences.ServerSettingsDescriptions.CLIENT_CERTIFICATE_ALIAS
import app.smallthings.email.legacy.preferences.ServerSettingsDescriptions.CONNECTION_SECURITY
import app.smallthings.email.legacy.preferences.ServerSettingsDescriptions.HOST
import app.smallthings.email.legacy.preferences.ServerSettingsDescriptions.PASSWORD
import app.smallthings.email.legacy.preferences.ServerSettingsDescriptions.PORT
import app.smallthings.email.legacy.preferences.ServerSettingsDescriptions.USERNAME

internal fun ValidatedSettings.Server.toServerSettings(): ServerSettings {
    val host = settings[HOST] as String
    val port = settings[PORT] as Int
    val connectionSecurity = ConnectionSecurity.valueOf(settings[CONNECTION_SECURITY] as String)
    val authenticationType = AuthType.valueOf(settings[AUTHENTICATION_TYPE] as String)
    val username = (settings[USERNAME] as? String) ?: ""
    val rawPassword = settings[PASSWORD] as? String
    val password = if (authenticationType == AuthType.XOAUTH2) "" else rawPassword
    val clientCertificateAlias = settings[CLIENT_CERTIFICATE_ALIAS] as? String

    return ServerSettings(
        type,
        host,
        port,
        connectionSecurity,
        authenticationType,
        username,
        password,
        clientCertificateAlias,
        extras,
    )
}
