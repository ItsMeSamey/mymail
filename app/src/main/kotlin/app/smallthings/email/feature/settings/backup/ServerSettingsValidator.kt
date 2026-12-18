package app.smallthings.email.legacy.preferences

import app.smallthings.email.legacy.preferences.ServerSettingsDescriptions.AUTHENTICATION_TYPE
import app.smallthings.email.legacy.preferences.ServerSettingsDescriptions.CLIENT_CERTIFICATE_ALIAS
import app.smallthings.email.legacy.preferences.ServerSettingsDescriptions.CONNECTION_SECURITY
import app.smallthings.email.legacy.preferences.ServerSettingsDescriptions.HOST
import app.smallthings.email.legacy.preferences.ServerSettingsDescriptions.PASSWORD
import app.smallthings.email.legacy.preferences.ServerSettingsDescriptions.PORT
import app.smallthings.email.legacy.preferences.ServerSettingsDescriptions.USERNAME
import app.smallthings.email.legacy.preferences.ServerTypeConverter.toServerSettingsType
import app.smallthings.email.legacy.preferences.Settings.InvalidSettingValueException

internal class ServerSettingsValidator(
    private val settingsDescriptions: SettingsDescriptions = ServerSettingsDescriptions.SETTINGS,
) {
    fun validate(contentVersion: Int, server: SettingsFile.Server, last: Settings.Replay? = null): ValidatedSettings.Server {
        val settings = convertServerSettingsToMap(server)

        val validatedSettings = Settings.validate(contentVersion, settingsDescriptions, settings, true, last)

        if (validatedSettings[AUTHENTICATION_TYPE] !is String) {
            throw InvalidSettingValueException("Missing '$AUTHENTICATION_TYPE' value")
        }

        if (validatedSettings[CONNECTION_SECURITY] !is String) {
            throw InvalidSettingValueException("Missing '$CONNECTION_SECURITY' value")
        }

        return ValidatedSettings.Server(
            type = toServerSettingsType(server.type!!),
            settings = validatedSettings,
            extras = server.extras.orEmpty(),
        )
    }

    private fun convertServerSettingsToMap(server: SettingsFile.Server): SettingsMap {
        return buildMap {
            server.host?.let { host -> put(HOST, host) }
            server.port?.let { port -> put(PORT, port) }
            server.connectionSecurity?.let { connectionSecurity -> put(CONNECTION_SECURITY, connectionSecurity) }
            server.authenticationType?.let { authenticationType -> put(AUTHENTICATION_TYPE, authenticationType) }
            server.username?.let { username -> put(USERNAME, username) }
            server.password?.let { password -> put(PASSWORD, password) }
            server.clientCertificateAlias?.let { clientCertificateAlias ->
                put(CLIENT_CERTIFICATE_ALIAS, clientCertificateAlias)
            }
        }
    }
}
