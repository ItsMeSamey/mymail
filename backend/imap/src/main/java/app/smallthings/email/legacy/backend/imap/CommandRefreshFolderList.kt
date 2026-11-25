package app.smallthings.email.legacy.backend.imap

import app.smallthings.email.legacy.backend.api.BackendStorage
import app.smallthings.email.legacy.backend.api.FolderInfo
import app.smallthings.email.legacy.backend.api.updateFolders
import app.smallthings.email.legacy.mail.FolderType
import app.smallthings.email.legacy.mail.store.imap.FolderListItem
import app.smallthings.email.legacy.mail.store.imap.ImapStore
import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.legacy.logging.Log
import app.smallthings.email.feature.mail.folder.api.FolderPathDelimiter

private const val TAG = "CommandRefreshFolderList"

internal class CommandRefreshFolderList(
    private val backendStorage: BackendStorage,
    private val imapStore: ImapStore,
    private val logger: Logger = Log,
) {

    private val LegacyFolderListItem.normalizedServerId: String
        get() = imapStore.combinedPrefix?.let {
            serverId.removePrefix(prefix = it)
        } ?: serverId

    fun refreshFolderList(): FolderPathDelimiter? {
        logger.verbose(TAG) { "refreshFolderList() called" }
        val folders = imapStore.getFolders()
        val folderPathDelimiter = folders.firstOrNull { it.folderPathDelimiter != null }?.folderPathDelimiter
        val foldersOnServer = folders.toLegacyFolderList()
        val oldFolderServerIds = backendStorage.getFolderServerIds()

        backendStorage.updateFolders {
            val foldersToCreate = mutableListOf<FolderInfo>()
            for (folder in foldersOnServer) {
                if (folder.normalizedServerId !in oldFolderServerIds) {
                    foldersToCreate.add(
                        FolderInfo(
                            serverId = folder.normalizedServerId,
                            name = folder.name,
                            type = folder.type,
                        ),
                    )
                } else {
                    changeFolder(folderServerId = folder.normalizedServerId, name = folder.name, type = folder.type)
                }
            }

            logger.verbose(TAG) { "refreshFolderList: creating ${foldersToCreate.size} folders" }
            createFolders(foldersToCreate)

            val newFolderServerIds = foldersOnServer.map { it.normalizedServerId }
            val removedFolderServerIds = oldFolderServerIds - newFolderServerIds
            logger.verbose(TAG) { "refreshFolderList: removing ${removedFolderServerIds.size} folders" }
            deleteFolders(removedFolderServerIds)
        }
        return folderPathDelimiter
    }
}

private fun List<FolderListItem>.toLegacyFolderList(): List<LegacyFolderListItem> {
    return this
        .map { LegacyFolderListItem(serverId = it.serverId, name = it.name, type = it.type) }
}

private data class LegacyFolderListItem(
    val serverId: String,
    val name: String,
    val type: FolderType,
)
