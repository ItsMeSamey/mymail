package app.smallthings.email.compat.backend.demo

import app.smallthings.email.legacy.backend.api.BackendStorage
import app.smallthings.email.legacy.backend.api.FolderInfo
import app.smallthings.email.legacy.backend.api.updateFolders
import app.smallthings.email.feature.mail.folder.api.FOLDER_DEFAULT_PATH_DELIMITER
import app.smallthings.email.feature.mail.folder.api.FolderPathDelimiter

internal class CommandRefreshFolderList(
    private val backendStorage: BackendStorage,
    private val demoStore: DemoStore,
) {

    fun refreshFolderList(): FolderPathDelimiter? {
        val localFolderServerIds = backendStorage.getFolderServerIds().toSet()

        backendStorage.updateFolders {
            val remoteFolderServerIds = demoStore.getFolderIds()
            val foldersServerIdsToCreate = remoteFolderServerIds - localFolderServerIds
            val foldersToCreate = foldersServerIdsToCreate.mapNotNull { folderServerId ->
                demoStore.getFolder(folderServerId)?.let { folderData ->
                    FolderInfo(serverId = folderServerId, name = folderData.name, type = folderData.type)
                }
            }
            createFolders(foldersToCreate)

            val folderServerIdsToRemove = (localFolderServerIds - remoteFolderServerIds).toList()
            deleteFolders(folderServerIdsToRemove)
        }

        return FOLDER_DEFAULT_PATH_DELIMITER
    }
}
