package app.smallthings.email.legacy.backend.imap

import app.smallthings.email.feature.mail.folder.api.FolderPathDelimiter
import app.smallthings.email.legacy.backend.api.BackendStorage
import app.smallthings.email.legacy.backend.api.FolderInfo
import app.smallthings.email.legacy.backend.api.updateFolders
import app.smallthings.email.legacy.logging.Log
import app.smallthings.email.legacy.mail.store.imap.ImapStore
import app.smallthings.email.backend.FolderRoleBackend
import net.thunderbird.components.core.logging.Logger

private const val TAG = "CommandRefreshFolderList"

internal class CommandRefreshFolderList(
    private val backendStorage: BackendStorage,
    private val imapStore: ImapStore,
    private val logger: Logger = Log,
) {
    fun refreshFolderList(): FolderPathDelimiter? {
        logger.verbose(TAG) { "refreshFolderList() called" }
        val folders = imapStore.getFolders()
        val folderPathDelimiter = folders.firstOrNull { it.folderPathDelimiter != null }?.folderPathDelimiter
        val prefix = imapStore.combinedPrefix.orEmpty()
        val old = backendStorage.getRemoteFolderSnapshot()
        val plan = FolderRoleBackend.refresh(prefix, old, folders)
        val removedIds = old.mapIndexedNotNull { index, row -> if (plan[index] == 1) row.serverId else null }

        backendStorage.updateFolders {
            val foldersToCreate = mutableListOf<FolderInfo>()
            for ((index, folder) in folders.withIndex()) {
                when (val action = plan[old.size + index]) {
                    -1 -> continue
                    -2 -> foldersToCreate.add(FolderInfo(folder.serverId, folder.name, folder.type))
                    -3 -> foldersToCreate.add(FolderInfo(folder.serverId.removePrefix(prefix), folder.name, folder.type))
                    else -> changeFolder(old[action].serverId, folder.name, folder.type)
                }
            }

            logger.verbose(TAG) { "refreshFolderList: creating ${foldersToCreate.size} folders" }
            createFolders(foldersToCreate)
            logger.verbose(TAG) { "refreshFolderList: removing ${removedIds.size} folders" }
            deleteFolders(removedIds)
        }
        return folderPathDelimiter
    }
}
