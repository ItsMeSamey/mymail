package app.smallthings.email.legacy.backend.imap

import app.smallthings.email.legacy.backend.api.ImapTransferJournal
import app.smallthings.email.legacy.backend.api.Backend
import app.smallthings.email.legacy.backend.api.BackendPusher
import app.smallthings.email.legacy.backend.api.BackendPusherCallback
import app.smallthings.email.legacy.backend.api.BackendStorage
import app.smallthings.email.legacy.backend.api.MailboxSearchResult
import app.smallthings.email.legacy.backend.api.SyncConfig
import app.smallthings.email.legacy.backend.api.SyncListener
import app.smallthings.email.legacy.mail.BodyFactory
import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.mail.Part
import app.smallthings.email.legacy.mail.power.PowerManager
import app.smallthings.email.legacy.mail.store.imap.IdleRefreshManager
import app.smallthings.email.legacy.mail.store.imap.ImapStore
import app.smallthings.email.legacy.mail.transport.smtp.SmtpTransport
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.feature.mail.folder.api.FolderPathDelimiter

class ImapBackend(
    private val accountName: String,
    backendStorage: BackendStorage,
    internal val imapStore: ImapStore,
    private val powerManager: PowerManager,
    private val idleRefreshManager: IdleRefreshManager,
    private val pushConfigProvider: ImapPushConfigProvider,
    private val smtpTransport: SmtpTransport,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : Backend {
    private val imapSync = ImapSync(accountName, backendStorage, imapStore)
    private val commandRefreshFolderList = CommandRefreshFolderList(backendStorage, imapStore)
    private val commandSetFlag = CommandSetFlag(imapStore)
    private val commandMarkAllAsRead = CommandMarkAllAsRead(imapStore)
    private val commandExpunge = CommandExpunge(imapStore)
    private val commandMoveOrCopyMessages = CommandMoveOrCopyMessages(imapStore)
    private val commandDelete = CommandDelete(imapStore)
    private val commandDeleteAll = CommandDeleteAll(imapStore)
    private val commandSearch = CommandSearch(imapStore)
    private val commandDownloadMessage = CommandDownloadMessage(backendStorage, imapStore)
    private val commandFetchMessage = CommandFetchMessage(imapStore)
    private val commandFindByMessageId = CommandFindByMessageId(imapStore)
    private val commandUploadMessage = CommandUploadMessage(imapStore)

    override val supportsFlags = true
    override val supportsExpunge = true
    override val supportsMove = true
    override val supportsCopy = true
    override val supportsUpload = true
    override val supportsTrashFolder = true
    override val supportsSearchByDate = true
    override val supportsFolderSubscriptions = true
    override val isPushCapable = true

    override fun refreshFolderList(): FolderPathDelimiter? {
        return commandRefreshFolderList.refreshFolderList()
    }

    override fun sync(folderServerId: String, syncConfig: SyncConfig, listener: SyncListener) =
        runBlocking(ioDispatcher) {
            imapSync.sync(folderServerId, syncConfig, listener)
        }

    override fun downloadMessage(syncConfig: SyncConfig, folderServerId: String, messageServerId: String) =
        runBlocking(ioDispatcher) {
            imapSync.downloadMessage(syncConfig, folderServerId, messageServerId)
        }

    override fun downloadMessageStructure(folderServerId: String, messageServerId: String) = runBlocking(ioDispatcher) {
        commandDownloadMessage.downloadMessageStructure(folderServerId, messageServerId)
    }

    override suspend fun downloadCompleteMessage(folderServerId: String, messageServerId: String) =
        withContext(ioDispatcher) {
            commandDownloadMessage.downloadCompleteMessage(folderServerId, messageServerId)
        }

    override suspend fun fetchBoundCompleteMessage(
        folderServerId: String, messageServerId: String, imapUidValidity: Long?, publish: (Message) -> Unit,
    ) = withContext(ioDispatcher) {
        commandDownloadMessage.downloadCompleteMessage(folderServerId, messageServerId, requireNotNull(imapUidValidity), publish)
    }

    override fun setFlag(folderServerId: String, messageServerIds: List<String>, flag: Flag, newState: Boolean) {
        commandSetFlag.setFlag(folderServerId, messageServerIds, flag, newState)
    }

    override fun forUidValidity(uidValidity: Long, journal: ImapTransferJournal?): Backend = object : Backend by this {
        override fun setFlag(folderServerId: String, messageServerIds: List<String>, flag: Flag, newState: Boolean) =
            commandSetFlag.setFlag(folderServerId, messageServerIds, flag, newState, uidValidity)

        override fun deleteMessages(folderServerId: String, messageServerIds: List<String>) =
            commandDelete.deleteMessages(folderServerId, messageServerIds, uidValidity)

        override fun expunge(folderServerId: String) = commandExpunge.expunge(folderServerId, uidValidity)
        override fun markAllAsRead(folderServerId: String) = commandMarkAllAsRead.markAllAsRead(folderServerId, uidValidity)

        override fun copyMessages(sourceFolderServerId: String, targetFolderServerId: String, messageServerIds: List<String>) =
            commandMoveOrCopyMessages.moveOrCopyMessages(sourceFolderServerId, targetFolderServerId, messageServerIds,
                isCopy = true, uidValidity = uidValidity, journal = journal)

        override fun moveMessages(sourceFolderServerId: String, targetFolderServerId: String, messageServerIds: List<String>) =
            commandMoveOrCopyMessages.moveOrCopyMessages(sourceFolderServerId, targetFolderServerId, messageServerIds,
                isCopy = false, uidValidity = uidValidity, journal = journal)

        override fun moveMessagesAndMarkAsRead(sourceFolderServerId: String, targetFolderServerId: String, messageServerIds: List<String>) =
            commandMoveOrCopyMessages.moveOrCopyMessages(sourceFolderServerId, targetFolderServerId, messageServerIds,
                isCopy = false, uidValidity = uidValidity, markRead = true, journal = journal)
    }

    override fun markAllAsRead(folderServerId: String) {
        commandMarkAllAsRead.markAllAsRead(folderServerId)
    }

    override fun expunge(folderServerId: String) {
        commandExpunge.expunge(folderServerId)
    }

    override fun deleteDraftIfIdentityMatches(folderServerId: String, messageId: String, expectedUid: String) {
        commandDelete.deleteDraftIfIdentityMatches(folderServerId, messageId, expectedUid)
    }

    override fun deleteMessages(folderServerId: String, messageServerIds: List<String>) {
        commandDelete.deleteMessages(folderServerId, messageServerIds)
    }

    override fun deleteAllMessages(folderServerId: String) {
        commandDeleteAll.deleteAll(folderServerId)
    }

    override fun moveMessages(
        sourceFolderServerId: String,
        targetFolderServerId: String,
        messageServerIds: List<String>,
    ): Map<String, String>? {
        return commandMoveOrCopyMessages.moveMessages(sourceFolderServerId, targetFolderServerId, messageServerIds)
    }

    override fun moveMessagesAndMarkAsRead(
        sourceFolderServerId: String,
        targetFolderServerId: String,
        messageServerIds: List<String>,
    ): Map<String, String>? {
        val uidMapping = commandMoveOrCopyMessages.moveMessages(
            sourceFolderServerId,
            targetFolderServerId,
            messageServerIds,
        )
        if (uidMapping != null) {
            setFlag(
                folderServerId = targetFolderServerId,
                messageServerIds = uidMapping.values.toList(),
                flag = Flag.SEEN,
                newState = true,
            )
        }
        return uidMapping
    }

    override fun copyMessages(
        sourceFolderServerId: String,
        targetFolderServerId: String,
        messageServerIds: List<String>,
    ): Map<String, String>? {
        return commandMoveOrCopyMessages.copyMessages(
            sourceFolderServerId = sourceFolderServerId,
            targetFolderServerId = targetFolderServerId,
            messageServerIds = messageServerIds,
        )
    }

    override fun search(
        folderServerId: String,
        query: String?,
        requiredFlags: Set<Flag>?,
        forbiddenFlags: Set<Flag>?,
        performFullTextSearch: Boolean,
    ): List<String> {
        return commandSearch.search(
            folderServerId = folderServerId,
            query = query,
            requiredFlags = requiredFlags,
            forbiddenFlags = forbiddenFlags,
            performFullTextSearch = performFullTextSearch,
        )
    }

    override fun searchWithGeneration(folderServerId: String, query: String, fullText: Boolean): MailboxSearchResult =
        commandSearch.searchWithGeneration(folderServerId, query, fullText)

    override fun fetchPart(folderServerId: String, messageServerId: String, part: Part, bodyFactory: BodyFactory) {
        commandFetchMessage.fetchPart(
            folderServerId = folderServerId,
            messageServerId = messageServerId,
            part = part,
            bodyFactory = bodyFactory,
        )
    }

    override fun findDraftByMessageId(folderServerId: String, messageId: String): String? {
        return commandFindByMessageId.findDraftByMessageId(folderServerId, messageId)
    }

    override fun findByMessageId(folderServerId: String, messageId: String): String? {
        return commandFindByMessageId.findByMessageId(folderServerId, messageId)
    }

    override fun uploadMessage(folderServerId: String, message: Message): String? {
        return commandUploadMessage.uploadMessage(folderServerId, message)
    }

    override fun sendMessage(message: Message) {
        smtpTransport.sendMessage(message)
    }

    override fun createPusher(callback: BackendPusherCallback): BackendPusher {
        return ImapBackendPusher(imapStore, powerManager, idleRefreshManager, pushConfigProvider, callback, accountName)
    }
}
