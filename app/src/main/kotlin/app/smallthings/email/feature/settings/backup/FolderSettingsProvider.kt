package app.smallthings.email.legacy.preferences

import app.smallthings.email.legacy.preferences.BackupPolicy.flag
import net.thunderbird.components.core.outcome.fold
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.feature.mail.folder.api.RemoteFolderDetails
import app.smallthings.email.feature.mail.folder.api.data.repository.RemoteFolderDetailsRepository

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
