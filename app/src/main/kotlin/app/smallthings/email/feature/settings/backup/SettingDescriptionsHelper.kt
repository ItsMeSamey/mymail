package app.smallthings.email.legacy.preferences

import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.feature.mail.folder.api.RemoteFolderDetails
import app.smallthings.email.feature.mail.folder.api.data.repository.RemoteFolderDetailsRepository
import app.smallthings.email.legacy.preferences.BackupPolicy.flag
import app.smallthings.email.legacy.preferences.ServerSettingsDescriptions.AUTHENTICATION_TYPE
import app.smallthings.email.legacy.preferences.ServerSettingsDescriptions.CLIENT_CERTIFICATE_ALIAS
import app.smallthings.email.legacy.preferences.ServerSettingsDescriptions.CONNECTION_SECURITY
import app.smallthings.email.legacy.preferences.ServerSettingsDescriptions.HOST
import app.smallthings.email.legacy.preferences.ServerSettingsDescriptions.PASSWORD
import app.smallthings.email.legacy.preferences.ServerSettingsDescriptions.PORT
import app.smallthings.email.legacy.preferences.ServerSettingsDescriptions.USERNAME
import app.smallthings.email.legacy.preferences.ServerTypeConverter.toServerSettingsType
import app.smallthings.email.legacy.preferences.Settings.InvalidSettingValueException
import app.smallthings.email.legacy.preferences.Settings.SettingsDescription
import java.util.TreeMap
import net.thunderbird.components.core.outcome.fold

internal typealias SettingDescriptionVersions = TreeMap<Int, SettingsDescription<*>?>
internal typealias SettingsDescriptions = Map<String, SettingDescriptionVersions>

internal fun versions(vararg pairs: Pair<Int, SettingsDescription<*>?>): SettingDescriptionVersions {
    return pairs.toMap(TreeMap<Int, SettingsDescription<*>?>())
}

class FolderSettingsProvider(private val remoteFolderDetailsRepository: RemoteFolderDetailsRepository) {
    suspend fun getFolderSettings(account: LegacyAccount): List<FolderSettings> {
        val folders = remoteFolderDetailsRepository
            .getAllByAccountId(account.id)
            .fold(
                onSuccess = { it },
                onFailure = { error ->
                    when (val throwable = error.throwable) {
                        null -> error("Unknown error while fetching remote folder details settings. Error: $error")
                        else -> throw throwable
                    }
                },
            )
        val rows = IntArray(folders.size) { index ->
            val folder = folders[index]
            flag(folder.isInTopGroup, 1) or flag(folder.isSyncEnabled, 2) or flag(folder.isVisible, 4) or
                flag(folder.isNotificationsEnabled, 8) or flag(folder.isPushEnabled, 16)
        }
        return BackupPolicy.project(3, 0, rows).map { folders[it].toFolderSettings() }
    }

    private fun RemoteFolderDetails.toFolderSettings(): FolderSettings {
        return FolderSettings(
            folder.serverId,
            isInTopGroup,
            isSyncEnabled,
            isVisible,
            isNotificationsEnabled,
            isPushEnabled,
        )
    }
}

data class FolderSettings(
    val serverId: String,
    val isInTopGroup: Boolean,
    val isSyncEnabled: Boolean,
    val isVisible: Boolean,
    val isNotificationsEnabled: Boolean,
    val isPushEnabled: Boolean,
)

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
