package app.smallthings.email.compat.backend.demo

import app.smallthings.email.compat.backend.demo.DemoHelper.createNewServerId
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.mail.folder.api.FOLDER_DEFAULT_PATH_DELIMITER
import app.smallthings.email.feature.mail.folder.api.FolderPathDelimiter
import app.smallthings.email.legacy.backend.api.Backend
import app.smallthings.email.legacy.backend.api.BackendFolder.MoreMessages
import app.smallthings.email.legacy.backend.api.BackendPusher
import app.smallthings.email.legacy.backend.api.BackendPusherCallback
import app.smallthings.email.legacy.backend.api.BackendStorage
import app.smallthings.email.legacy.backend.api.FolderInfo
import app.smallthings.email.legacy.backend.api.SyncConfig
import app.smallthings.email.legacy.backend.api.SyncListener
import app.smallthings.email.legacy.backend.api.updateFolders
import app.smallthings.email.legacy.mail.BodyFactory
import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.mail.MessageDownloadState
import app.smallthings.email.legacy.mail.Part
import app.smallthings.email.legacy.mail.internet.MimeMessage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream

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

internal class CommandSendMessage(
    private val backendStorage: BackendStorage,
    private val demoStore: DemoStore,
) {

    suspend fun sendMessage(message: Message) {
        val inboxServerId = demoStore.getInboxFolderId()
        val backendFolder = backendStorage.getFolder(inboxServerId)

        val newMessage = message.copy(uid = createNewServerId())
        backendFolder.saveMessage(newMessage, MessageDownloadState.FULL)
    }

    private fun Message.copy(uid: String): MimeMessage {
        val outputStream = ByteArrayOutputStream()
        writeTo(outputStream)
        val inputStream = ByteArrayInputStream(outputStream.toByteArray())
        return MimeMessage.parseMimeMessage(inputStream, false).apply {
            this.uid = uid
        }
    }
}

internal class CommandSync(
    private val backendStorage: BackendStorage,
    private val demoStore: DemoStore,
) {

    suspend fun sync(folderServerId: String, listener: SyncListener) {
        listener.syncStarted(folderServerId)

        val folder = demoStore.getFolder(folderServerId)
        if (folder == null) {
            listener.syncFailed(folderServerId, "Folder $folderServerId doesn't exist", null)
            return
        }

        val backendFolder = backendStorage.getFolder(folderServerId)

        val localMessageServerIds = backendFolder.getMessageServerIds()
        if (localMessageServerIds.isNotEmpty()) {
            backendFolder.recordSync(System.currentTimeMillis(), null)
            listener.syncFinished(folderServerId)
            return
        }

        for (messageServerId in folder.messageServerIds) {
            val message = demoStore.getMessage(folderServerId, messageServerId)
            backendFolder.saveMessage(message, MessageDownloadState.FULL)
            listener.syncNewMessage(folderServerId, messageServerId, isOldMessage = false)
        }

        backendFolder.setMoreMessages(MoreMessages.FALSE)
        backendFolder.recordSync(System.currentTimeMillis(), null)

        listener.syncFinished(folderServerId)
    }
}

class DemoBackend(
    private val backendStorage: BackendStorage,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : Backend {
    private val demoStore by lazy { DemoStore() }

    private val commandSync by lazy { CommandSync(backendStorage, demoStore) }
    private val commandRefreshFolderList by lazy { CommandRefreshFolderList(backendStorage, demoStore) }
    private val commandSendMessage by lazy { CommandSendMessage(backendStorage, demoStore) }

    override val supportsFlags: Boolean = true
    override val supportsExpunge: Boolean = false
    override val supportsMove: Boolean = true
    override val supportsCopy: Boolean = true
    override val supportsUpload: Boolean = true
    override val supportsTrashFolder: Boolean = true
    override val supportsSearchByDate: Boolean = false
    override val supportsFolderSubscriptions: Boolean = false
    override val isPushCapable: Boolean = false

    override fun refreshFolderList(): FolderPathDelimiter? {
        return commandRefreshFolderList.refreshFolderList()
    }

    override fun sync(folderServerId: String, syncConfig: SyncConfig, listener: SyncListener) =
        runBlocking(ioDispatcher) {
            commandSync.sync(folderServerId, listener)
        }

    override fun downloadMessage(syncConfig: SyncConfig, folderServerId: String, messageServerId: String) {
        throw UnsupportedOperationException("not implemented")
    }

    override suspend fun downloadCompleteMessage(folderServerId: String, messageServerId: String) {
        throw UnsupportedOperationException("not implemented")
    }

    override fun setFlag(folderServerId: String, messageServerIds: List<String>, flag: Flag, newState: Boolean) = Unit

    override fun markAllAsRead(folderServerId: String) = Unit

    override fun expunge(folderServerId: String) {
        throw UnsupportedOperationException("not implemented")
    }

    override fun deleteMessages(folderServerId: String, messageServerIds: List<String>) = Unit

    override fun deleteAllMessages(folderServerId: String) = Unit

    override fun moveMessages(
        sourceFolderServerId: String,
        targetFolderServerId: String,
        messageServerIds: List<String>,
    ): Map<String, String> {
        // We do just enough to simulate a successful operation on the server.
        return messageServerIds.associateWith { createNewServerId() }
    }

    override fun moveMessagesAndMarkAsRead(
        sourceFolderServerId: String,
        targetFolderServerId: String,
        messageServerIds: List<String>,
    ): Map<String, String> {
        // We do just enough to simulate a successful operation on the server.
        return messageServerIds.associateWith { createNewServerId() }
    }

    override fun copyMessages(
        sourceFolderServerId: String,
        targetFolderServerId: String,
        messageServerIds: List<String>,
    ): Map<String, String> {
        // We do just enough to simulate a successful operation on the server.
        return messageServerIds.associateWith { createNewServerId() }
    }

    override fun search(
        folderServerId: String,
        query: String?,
        requiredFlags: Set<Flag>?,
        forbiddenFlags: Set<Flag>?,
        performFullTextSearch: Boolean,
    ): app.smallthings.email.legacy.backend.api.MailboxSearchResult {
        throw UnsupportedOperationException("not implemented")
    }

    override fun fetchPart(folderServerId: String, messageServerId: String, part: Part, bodyFactory: BodyFactory) {
        throw UnsupportedOperationException("not implemented")
    }

    override fun findByMessageId(folderServerId: String, messageId: String): String? {
        throw UnsupportedOperationException("not implemented")
    }

    // The demo transport produces synthetic UIDs without persisting a remote mailbox.
    override fun deleteDraftIfIdentityMatches(folderServerId: String, messageId: String, expectedUid: String) = Unit

    override fun findDraftByMessageId(folderServerId: String, messageId: String): String? = null

    override fun confirmDraftUpload(folderServerId: String, messageId: String, reportedUid: String?): String? {
        return reportedUid
    }

    override fun uploadMessage(folderServerId: String, message: Message): String {
        return createNewServerId()
    }

    override fun sendMessage(message: Message) = runBlocking(ioDispatcher) {
        commandSendMessage.sendMessage(message)
    }

    override fun createPusher(callback: BackendPusherCallback): BackendPusher {
        throw UnsupportedOperationException("not implemented")
    }
}

internal class DemoDataLoader {

    @OptIn(ExperimentalSerializationApi::class)
    fun loadFolders(): DemoFolders {
        return getResourceAsStream("/mailbox/contents.json").use { inputStream ->
            Json.decodeFromStream<DemoFolders>(inputStream)
        }
    }

    fun loadMessage(folderServerId: String, messageServerId: String): Message {
        return getResourceAsStream("/mailbox/$folderServerId/$messageServerId.eml").use { inputStream ->
            MimeMessage.parseMimeMessage(inputStream, false).apply {
                uid = messageServerId
            }
        }
    }

    private fun getResourceAsStream(name: String): InputStream {
        return this.javaClass.getResourceAsStream(name) ?: error("Resource '$name' not found")
    }
}

@Serializable
internal data class DemoFolder(
    val name: String,
    val type: FolderType,
    val messageServerIds: List<String>,
    val subFolders: DemoFolders? = null,
)

internal typealias DemoFolders = Map<String, DemoFolder>

internal class DemoStore(
    private val demoDataLoader: DemoDataLoader = DemoDataLoader(),
) {
    private val demoFolders: DemoFolders by lazy { flattenDemoFolders(demoDataLoader.loadFolders()) }

    fun getFolder(folderServerId: String): DemoFolder? {
        return demoFolders[folderServerId]
    }

    fun getFolderIds(): Set<String> {
        return demoFolders.keys
    }

    fun getInboxFolderId(): String {
        return demoFolders.filterValues { it.type == FolderType.INBOX }.keys.first()
    }

    fun getMessage(folderServerId: String, messageServerId: String): Message {
        return demoDataLoader.loadMessage(folderServerId, messageServerId)
    }

    // This is a workaround for the fact that the backend doesn't support nested folders
    private fun flattenDemoFolders(
        demoFolders: DemoFolders,
        parentName: String = "",
        parentServerId: String = "",
    ): DemoFolders {
        val flatFolders = mutableMapOf<String, DemoFolder>()
        for ((folderServerId, demoFolder) in demoFolders) {
            val fullName = if (parentName.isEmpty()) {
                demoFolder.name
            } else {
                "$parentName/${demoFolder.name}"
            }
            val fullServerId = if (parentServerId.isEmpty()) {
                folderServerId
            } else {
                "$parentServerId/$folderServerId"
            }
            flatFolders[fullServerId] = demoFolder.copy(name = fullName)

            val subFolders = demoFolder.subFolders
            if (subFolders != null) {
                flatFolders.putAll(
                    from = flattenDemoFolders(
                        demoFolders = demoFolder.subFolders,
                        parentName = fullName,
                        parentServerId = fullServerId,
                    ),
                )
            }
        }
        return flatFolders
    }
}
