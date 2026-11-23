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
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.core.preference.storage.StorageEditor
import app.smallthings.email.feature.account.storage.legacy.serializer.ServerSettingsDtoSerializer

internal class ServerSettingsWriter(
    private val serverSettingsDtoSerializer: ServerSettingsDtoSerializer,
    private val generalSettingsManager: GeneralSettingsManager,
) {
    fun writeServerSettings(
        editor: StorageEditor,
        key: String,
        server: ValidatedSettings.Server,
    ) {
        val serverSettings = createServerSettings(server)
        val serverSettingsJson = serverSettingsDtoSerializer.serialize(serverSettings)
        editor.putStringWithLogging(
            key,
            serverSettingsJson,
            generalSettingsManager.getConfig().debugging.isDebugLoggingEnabled,
            generalSettingsManager.getConfig().debugging.isSensitiveLoggingEnabled,
        )
    }

    fun createServerSettings(server: ValidatedSettings.Server): ServerSettings {
        val validatedSettings = server.settings

        val host = validatedSettings[HOST] as String
        val port = validatedSettings[PORT] as Int
        val connectionSecurity = ConnectionSecurity.valueOf(validatedSettings[CONNECTION_SECURITY] as String)
        val authenticationType = AuthType.valueOf(validatedSettings[AUTHENTICATION_TYPE] as String)
        val username = (validatedSettings[USERNAME] as? String) ?: ""
        val rawPassword = validatedSettings[PASSWORD] as? String
        val password = if (authenticationType == AuthType.XOAUTH2) "" else rawPassword
        val clientCertificateAlias = validatedSettings[CLIENT_CERTIFICATE_ALIAS] as? String

        return ServerSettings(
            server.type,
            host,
            port,
            connectionSecurity,
            authenticationType,
            username,
            password,
            clientCertificateAlias,
            server.extras,
        )
    }
}
