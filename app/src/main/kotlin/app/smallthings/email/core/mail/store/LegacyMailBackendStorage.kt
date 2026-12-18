package app.smallthings.email.legacy.mailstore

import app.smallthings.email.compat.legacy.mailstore.CreateFolderInfo
import app.smallthings.email.compat.legacy.mailstore.MessageStore
import app.smallthings.email.legacy.backend.api.BackendFolder
import app.smallthings.email.legacy.backend.api.BackendFolderUpdater
import app.smallthings.email.legacy.backend.api.BackendStorage
import app.smallthings.email.legacy.backend.api.FolderInfo
import kotlinx.coroutines.runBlocking
import app.smallthings.email.feature.mail.folder.FolderType

class LegacyMailBackendStorage(
    private val messageStore: MessageStore,
    private val folderSettingsProvider: FolderSettingsProvider,
    private val saveMessageDataCreator: SaveMessageDataCreator,
    private val listeners: List<BackendFoldersRefreshListener>,
) : BackendStorage {
    override fun getFolder(folderServerId: String): BackendFolder {
        return LegacyMailBackendFolder(messageStore, saveMessageDataCreator, folderServerId)
    }

    override fun getFolderServerIds(): List<String> {
        return messageStore.getFolders(excludeLocalOnly = true) { folder -> folder.serverIdOrThrow() }
    }

    override fun getRemoteFolderSnapshot(): List<FolderInfo> =
        messageStore.getFolders(excludeLocalOnly = true) { FolderInfo(it.serverIdOrThrow(), it.name, it.type) }

    override fun createFolderUpdater(): BackendFolderUpdater {
        return LegacyMailBackendFolderUpdater()
    }

    override fun getExtraString(name: String): String? {
        return messageStore.getExtraString(name)
    }

    override fun setExtraString(name: String, value: String) {
        messageStore.setExtraString(name, value)
    }

    override fun getExtraNumber(name: String): Long? {
        return messageStore.getExtraNumber(name)
    }

    override fun setExtraNumber(name: String, value: Long) {
        messageStore.setExtraNumber(name, value)
    }

    private inner class LegacyMailBackendFolderUpdater : BackendFolderUpdater {
        private val completions = listeners.map { it.onBeforeFolderListRefresh() }

        override fun existingArchiveId(serverId: String): Long? =
            messageStore.getFolder(serverId) { row ->
                row.id.takeIf { !row.isLocalOnly && row.serverId == serverId && row.type == FolderType.ARCHIVE }
            }

        override fun createFolders(folders: List<FolderInfo>): Set<Long> {
            if (folders.isEmpty()) return emptySet()

            val createFolderInfo = folders.map { folderInfo ->
                CreateFolderInfo(
                    serverId = folderInfo.serverId,
                    name = folderInfo.name,
                    type = folderInfo.type,
                    settings = folderSettingsProvider.getFolderSettings(folderInfo.serverId),
                )
            }
            return messageStore.createFolders(createFolderInfo)
        }

        override fun deleteFolders(folderServerIds: List<String>) {
            if (folderServerIds.isNotEmpty()) {
                messageStore.deleteFolders(folderServerIds)
            }
        }

        override fun changeFolder(folderServerId: String, name: String, type: FolderType) {
            messageStore.changeFolder(folderServerId, name, type)
        }

        override fun close() {
            runBlocking { completions.forEach { it() } }
        }
    }
}
