package app.smallthings.email.legacy.backend.imap

import app.smallthings.email.legacy.backend.api.ImapTransferJournal
import app.smallthings.email.legacy.backend.api.Backend
import app.smallthings.email.legacy.backend.api.BackendPusher
import app.smallthings.email.legacy.backend.api.BackendPusherCallback
import app.smallthings.email.legacy.backend.api.BackendStorage
import app.smallthings.email.legacy.backend.api.MailboxSearchResult
import app.smallthings.email.legacy.backend.api.SyncConfig
import app.smallthings.email.legacy.backend.api.SyncListener
import app.smallthings.email.legacy.logging.Log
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
    private val commandMoveOrCopyMessages = CommandMoveOrCopyMessages(imapStore)
    private val commandSearch = CommandSearch(imapStore)
    private val commandDownloadMessage = CommandDownloadMessage(backendStorage, imapStore)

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

    override fun downloadSearchPage(page: app.smallthings.email.legacy.backend.api.SearchPage) = runBlocking(ioDispatcher) {
        commandDownloadMessage.downloadSearchPage(page)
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
        applyFlags(folderServerId, messageServerIds, flag, newState)
    }

    override fun forUidValidity(uidValidity: Long, journal: ImapTransferJournal?): Backend = object : Backend by this {
        override fun setFlag(folderServerId: String, messageServerIds: List<String>, flag: Flag, newState: Boolean) =
            applyFlags(folderServerId, messageServerIds, flag, newState, uidValidity)

        override fun deleteMessages(folderServerId: String, messageServerIds: List<String>) =
            removeMessages(folderServerId, messageServerIds, uidValidity)

        override fun expunge(folderServerId: String) = expungeFolder(folderServerId, uidValidity)
        override fun markAllAsRead(folderServerId: String) = markFolderRead(folderServerId, uidValidity)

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

    private fun applyFlags(id: String, uids: List<String>, flag: Flag, state: Boolean, epoch: Long? = null) {
        if (uids.isEmpty()) return
        imapStore.selected(id, Selected.FLAGS, epoch) {
            setFlags(uids.map(this::getMessage), setOf(flag), state)
        }
    }

    private fun markFolderRead(id: String, epoch: Long? = null) =
        imapStore.selected(id, Selected.MARK_ALL, epoch) { setFlagsForAllMessages(setOf(Flag.SEEN), true) }

    private fun expungeFolder(id: String, epoch: Long? = null) {
        Log.d("CommandExpunge", "processPendingExpunge: started")
        imapStore.selected(id, Selected.EXPUNGE, epoch) {
            expunge()
            Log.d("CommandExpunge", "processPendingExpunge: complete")
        }
    }

    private fun removeMessages(id: String, uids: List<String>, epoch: Long? = null) =
        imapStore.selected(id, Selected.DELETE, epoch) { deleteMessages(uids.map(this::getMessage)) }

    override fun markAllAsRead(folderServerId: String) = markFolderRead(folderServerId)
    override fun expunge(folderServerId: String) = expungeFolder(folderServerId)

    override fun deleteDraftIfIdentityMatches(folderServerId: String, messageId: String, expectedUid: String) =
        imapStore.selected(folderServerId, Selected.DELETE_DRAFT) { deleteDraftIfIdentityMatches(messageId, expectedUid) }

    override fun deleteMessages(folderServerId: String, messageServerIds: List<String>) =
        removeMessages(folderServerId, messageServerIds)

    override fun deleteAllMessages(folderServerId: String) =
        imapStore.selected(folderServerId, Selected.DELETE_ALL) { deleteAllMessages() }

    override fun moveMessages(sourceFolderServerId: String, targetFolderServerId: String, messageServerIds: List<String>) =
        commandMoveOrCopyMessages.moveOrCopyMessages(sourceFolderServerId, targetFolderServerId, messageServerIds, isCopy = false)

    override fun moveMessagesAndMarkAsRead(
        sourceFolderServerId: String, targetFolderServerId: String, messageServerIds: List<String>,
    ): Map<String, String>? {
        val mapping = moveMessages(sourceFolderServerId, targetFolderServerId, messageServerIds)
        if (mapping != null) setFlag(targetFolderServerId, mapping.values.toList(), Flag.SEEN, true)
        return mapping
    }

    override fun copyMessages(sourceFolderServerId: String, targetFolderServerId: String, messageServerIds: List<String>) =
        commandMoveOrCopyMessages.moveOrCopyMessages(sourceFolderServerId, targetFolderServerId, messageServerIds, isCopy = true)

    override fun search(
        folderServerId: String,
        query: String?,
        requiredFlags: Set<Flag>?,
        forbiddenFlags: Set<Flag>?,
        performFullTextSearch: Boolean,
    ): MailboxSearchResult = commandSearch.search(folderServerId, query, requiredFlags, forbiddenFlags, performFullTextSearch)

    override fun searchWithGeneration(folderServerId: String, query: String, fullText: Boolean): MailboxSearchResult =
        commandSearch.searchWithGeneration(folderServerId, query, fullText)

    override fun fetchPart(folderServerId: String, messageServerId: String, part: Part, bodyFactory: BodyFactory) =
        imapStore.selected(folderServerId, Selected.PART) { fetchPart(getMessage(messageServerId), part, bodyFactory, -1) }

    override fun findDraftByMessageId(folderServerId: String, messageId: String) =
        imapStore.selected(folderServerId, Selected.FIND_DRAFT) { getUniqueUidFromMessageId(messageId) }

    override fun findByMessageId(folderServerId: String, messageId: String) =
        imapStore.selected(folderServerId, Selected.FIND) { getUidFromMessageId(messageId) }

    override fun uploadMessage(folderServerId: String, message: Message): String? =
        imapStore.selected(folderServerId, Selected.APPEND) {
            val localUid = message.uid
            appendMessages(listOf(message))?.get(localUid)
        }

    override fun sendMessage(message: Message) {
        smtpTransport.sendMessage(message)
    }

    override fun createPusher(callback: BackendPusherCallback): BackendPusher {
        return ImapBackendPusher(imapStore, powerManager, idleRefreshManager, pushConfigProvider, callback, accountName)
    }
}
