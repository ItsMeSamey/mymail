package app.smallthings.email.legacy.backend.imap

import app.smallthings.email.feature.mail.folder.api.FolderPathDelimiter
import app.smallthings.email.legacy.backend.api.BackendStorage
import app.smallthings.email.legacy.backend.api.FolderInfo
import app.smallthings.email.legacy.backend.api.updateFolders
import app.smallthings.email.legacy.logging.Log
import app.smallthings.email.legacy.mail.store.imap.ImapStore
import app.smallthings.email.legacy.mail.store.imap.logicalImapMailboxName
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
        val oldIds = backendStorage.getFolderServerIds().toSet()
        val removedIds = oldIds.toMutableSet()
        val ambiguousIds = mutableSetOf<String>()

        // Older refreshes could retain the full decoded LIST name while the namespace was wire-encoded.
        // Neither spelling authorizes deleting a row that might contain offline mail.
        fun retain(id: String) {
            if (id in oldIds && !removedIds.remove(id)) ambiguousIds.add(id)
        }

        val relativeIds = folders.map { folder ->
            val full = folder.serverId
            val relative = full.removePrefix(prefix)
            retain(full)
            if (relative != full) retain(relative)
            relative
        }

        backendStorage.updateFolders {
            val foldersToCreate = mutableListOf<FolderInfo>()
            for ((index, folder) in folders.withIndex()) {
                val full = folder.serverId
                val relative = relativeIds[index]
                // A retained spelling might address a different mailbox (e.g. global INBOX).
                val relativeAddressesFolder = logicalImapMailboxName(relative, prefix) == full
                val id = when {
                    // Two addressable stored rows: don't merge or reclassify either one.
                    relativeAddressesFolder && relative != full && relative in oldIds && full in oldIds -> continue
                    full in oldIds || !relativeAddressesFolder -> full
                    else -> relative
                }
                if (id in ambiguousIds || logicalImapMailboxName(id, prefix) != full) continue

                if (id in oldIds) {
                    changeFolder(folderServerId = id, name = folder.name, type = folder.type)
                } else {
                    foldersToCreate.add(FolderInfo(serverId = id, name = folder.name, type = folder.type))
                }
            }

            logger.verbose(TAG) { "refreshFolderList: creating ${foldersToCreate.size} folders" }
            createFolders(foldersToCreate)
            logger.verbose(TAG) { "refreshFolderList: removing ${removedIds.size} folders" }
            deleteFolders(removedIds.toList())
        }
        return folderPathDelimiter
    }
}
