package app.smallthings.email.legacy.backend.api

import app.smallthings.email.feature.mail.folder.FolderType
import java.io.Closeable
import app.smallthings.email.core.common.exception.MessagingException

interface BackendStorage {
    fun getFolder(folderServerId: String): BackendFolder

    fun getFolderServerIds(): List<String>
    fun getRemoteFolderSnapshot(): List<FolderInfo>

    fun createFolderUpdater(): BackendFolderUpdater

    fun getExtraString(name: String): String?
    fun setExtraString(name: String, value: String)
    fun getExtraNumber(name: String): Long?
    fun setExtraNumber(name: String, value: Long)
}

interface BackendFolderUpdater : Closeable {
    /** Only the same remote archive may be reused after a partially committed create. */
    fun existingArchiveId(serverId: String): Long? = null

    @Throws(MessagingException::class)
    fun createFolders(folders: List<FolderInfo>): Set<Long>
    fun deleteFolders(folderServerIds: List<String>)

    @Throws(MessagingException::class)
    fun changeFolder(folderServerId: String, name: String, type: FolderType)
}

fun BackendFolderUpdater.createFolder(folder: FolderInfo): Long? = createFolders(listOf(folder)).firstOrNull()

inline fun <T> BackendStorage.updateFolders(block: BackendFolderUpdater.() -> T): T {
    return createFolderUpdater().use { it.block() }
}
