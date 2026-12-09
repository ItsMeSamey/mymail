@file:Suppress("TooGenericExceptionCaught")

package app.smallthings.email.legacy.controller

import app.smallthings.email.legacy.backend.api.ImapTransferJournal
import app.smallthings.email.legacy.ui.settings.general.StorageQuotaMaintenance

import android.database.sqlite.SQLiteException
import app.smallthings.email.legacy.mail.internet.MessageExtractor
import app.smallthings.email.legacy.mailstore.ComposeAction
import app.smallthings.email.legacy.mailstore.ComposeActionStore
import android.content.Context
import android.os.Process
import android.os.SystemClock
import androidx.annotation.VisibleForTesting
import app.smallthings.email.compat.legacy.di.DI
import app.smallthings.email.compat.legacy.mailstore.FolderDetailsAccessor
import app.smallthings.email.compat.legacy.mailstore.MessageStoreManager
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.compat.legacy.message.controller.MessagingControllerMailChecker
import app.smallthings.email.compat.legacy.message.controller.MessagingControllerRegistry
import app.smallthings.email.compat.legacy.message.controller.MessagingListener
import app.smallthings.email.compat.legacy.message.controller.SimpleMessagingListener
import app.smallthings.email.legacy.LegacyMail
import app.smallthings.email.core.common.mail.Protocols
import app.smallthings.email.legacy.backend.BackendManager
import app.smallthings.email.legacy.backend.api.Backend
import app.smallthings.email.legacy.account.captureIncomingMailboxScope
import app.smallthings.email.legacy.backend.api.SyncConfig
import app.smallthings.email.legacy.backend.api.SyncListener
import app.smallthings.email.legacy.controller.ControllerExtension.ControllerInternals
import app.smallthings.email.legacy.backend.api.PendingMailboxChanged
import app.smallthings.email.legacy.backend.api.IMAP_UID_VALIDITY
import app.smallthings.email.legacy.controller.MessagingControllerCommands.PendingFolderMutation
import app.smallthings.email.legacy.controller.MessagingControllerCommands.PendingAppend
import app.smallthings.email.legacy.controller.MessagingControllerCommands.PendingCommand
import app.smallthings.email.legacy.controller.MessagingControllerCommands.PendingDelete
import app.smallthings.email.legacy.controller.MessagingControllerCommands.PendingEmptySpam
import app.smallthings.email.legacy.controller.MessagingControllerCommands.PendingEmptyTrash
import app.smallthings.email.legacy.controller.MessagingControllerCommands.PendingExpunge
import app.smallthings.email.legacy.controller.MessagingControllerCommands.PendingMarkAllAsRead
import app.smallthings.email.legacy.controller.MessagingControllerCommands.PendingMoveAndMarkAsRead
import app.smallthings.email.legacy.controller.MessagingControllerCommands.PendingMoveOrCopy
import app.smallthings.email.legacy.controller.MessagingControllerCommands.PendingReplace
import app.smallthings.email.legacy.controller.MessagingControllerCommands.PendingSetFlag
import app.smallthings.email.android.BuildConfig
import app.smallthings.email.legacy.helper.MutableBoolean
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.AuthenticationFailedException
import app.smallthings.email.legacy.mail.CertificateValidationException
import app.smallthings.email.legacy.mail.DefiniteSubmissionFailureException
import app.smallthings.email.legacy.mail.FetchProfile
import app.smallthings.email.legacy.mail.FolderType
import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.mail.MessageDownloadState
import app.smallthings.email.legacy.mail.Part
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.mail.power.PowerManager
import app.smallthings.email.legacy.mail.power.WakeLock
import app.smallthings.email.legacy.mailstore.LocalFolder
import app.smallthings.email.legacy.mailstore.LocalMessage
import app.smallthings.email.legacy.mailstore.LocalMessageTransactionCallbacks
import app.smallthings.email.legacy.mailstore.LocalStore
import app.smallthings.email.legacy.mailstore.LocalPart
import app.smallthings.email.legacy.storage.messages.DataLocation
import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import app.smallthings.email.legacy.mailstore.MessageListCache
import app.smallthings.email.legacy.mailstore.OutboxDeliveryException
import app.smallthings.email.legacy.mailstore.OutboxDeliveryStatus
import app.smallthings.email.legacy.mailstore.OutboxDraftMoveResult
import app.smallthings.email.legacy.mailstore.OutboxFilingResult
import app.smallthings.email.legacy.mailstore.OutboxSubmission
import app.smallthings.email.legacy.mailstore.SaveMessageDataCreator
import app.smallthings.email.legacy.mailstore.SendState
import app.smallthings.email.legacy.mailstore.folder.OutboxFolderStorage
import app.smallthings.email.legacy.notification.NotificationController
import app.smallthings.email.legacy.notification.NotificationStrategy
import java.util.Date
import java.util.EnumSet
import java.util.LinkedList
import java.util.concurrent.BlockingQueue
import java.util.concurrent.CancellationException
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.PriorityBlockingQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.Volatile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.core.android.account.AccountDefaultsProvider
import app.smallthings.email.core.android.account.DeletePolicy
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.core.common.exception.rootCauseMessage
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.core.featureflag.FeatureFlagProvider
import app.smallthings.email.core.featureflag.keys.GeneratedFeatureFlagKey
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.api.OutboxFolderManager
import app.smallthings.email.feature.mail.folder.api.hasPendingMessagesSync
import app.smallthings.email.feature.mail.message.list.LocalDeleteOperationDecider
import app.smallthings.email.feature.mail.message.list.deletesImmediatelyFrom
import app.smallthings.email.feature.mail.message.list.LocalMessageUidPrefixProvider
import app.smallthings.email.feature.notification.api.NotificationManager
import app.smallthings.email.feature.notification.api.content.AuthenticationErrorNotification
import app.smallthings.email.feature.search.legacy.LocalMessageSearch

/**
 * Starts a long-running (application) Thread that will run through commands that require remote mailbox access. This
 * class is used to serialize and prioritize these commands. Each method that will submit a command requires a
 * MessagingListener instance to be provided. It is expected that that listener has also been added as a registered
 * listener using addListener(). When a command is to be executed, if the listener that was provided with the command is
 * no longer registered the command is skipped. The design idea for the above is that when an Activity starts it
 * registers as a listener. When it is paused it removes itself. Thus, any commands that that activity submitted are
 * removed from the queue once the activity is no longer active.
 */
// TODO: Break MessagingController into smaller, focused classes (e.g. sending, move/copy, delete, sync) and remove
//  these suppressions.
@Suppress("LargeClass", "TooManyFunctions")
class MessagingController internal constructor(
    private val context: Context?,
    private val notificationController: NotificationController,
    private val notificationStrategy: NotificationStrategy,
    private val localStoreProvider: LocalStoreProvider,
    private val backendManager: BackendManager,
    private val messageStoreManager: MessageStoreManager,
    private val saveMessageDataCreator: SaveMessageDataCreator,
    private val localDeleteOperationDecider: LocalDeleteOperationDecider,
    private val localMessageUidPrefixProvider: LocalMessageUidPrefixProvider,
    controllerExtensions: List<ControllerExtension>,
    private val featureFlagProvider: FeatureFlagProvider,
    private val syncDebugLogger: Logger,
    private val logger: Logger,
    private val notificationManager: NotificationManager,
    outboxFolderManager: OutboxFolderManager,
    accountManager: LegacyAccountManager,
) : MessagingControllerRegistry, MessagingControllerMailChecker {
    private val controllerThread: Thread

    private val queuedCommands: BlockingQueue<Command> = PriorityBlockingQueue()
    val listeners: MutableSet<MessagingListener> = CopyOnWriteArraySet()
    private val threadPool: ExecutorService = Executors.newCachedThreadPool()
    private val memorizingMessagingListener = MemorizingMessagingListener()
    private val draftOperations: DraftOperations
    private data class LocalTransactionState(
        val accountId: AccountId,
        var processPending: Boolean = false,
        var pendingCommandInsertions: Long = 0,
    )
    private val localTransactionState = ThreadLocal<LocalTransactionState>()
    private val notificationOperations: NotificationOperations
    private val archiveOperations: ArchiveOperations
    private val outboxFolderManager: OutboxFolderManager
    private val notificationScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val accountManager: LegacyAccountManager

    @Volatile
    private var stopped = false

    private fun initializeControllerExtensions(controllerExtensions: List<ControllerExtension>) {
        if (controllerExtensions.isEmpty()) {
            return
        }

        val internals = object : ControllerInternals {
            override fun put(
                description: String, listener: MessagingListener?,
                runnable: Runnable,
            ) {
                this@MessagingController.put(description, listener, runnable)
            }

            override fun putBackground(
                description: String, listener: MessagingListener?,
                runnable: Runnable,
            ) {
                this@MessagingController.putBackground(description, listener, runnable)
            }
        }

        for (extension in controllerExtensions) {
            extension.init(this, backendManager, internals)
        }
    }

    @VisibleForTesting
    @Throws(InterruptedException::class)
    fun stop() {
        stopped = true
        controllerThread.interrupt()
        controllerThread.join(STOP_TIMEOUT_MILLIS)
    }

    private fun runInBackground() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
        while (!stopped) {
            var commandDescription: String? = null
            try {
                val command = queuedCommands.take()

                if (command != null) {
                    commandDescription = command.description

                    logger.info(TAG) {
                        "Running command '${command.description}', seq = ${command.sequence} " +
                            "(${if (command.isForegroundPriority) "foreground" else "background"} priority)"
                    }

                    command.runnable!!.run()

                    logger.info(TAG) { " Command '${command.description}' completed" }
                }
            } catch (e: Exception) {
                logger.error(TAG, e) { "Error running command '$commandDescription'" }
            }
        }
    }

    private fun put(description: String?, listener: MessagingListener?, runnable: Runnable) {
        putCommand(queuedCommands, description, listener, runnable, true)
    }

    fun putBackground(description: String?, listener: MessagingListener?, runnable: Runnable) {
        putCommand(queuedCommands, description, listener, runnable, false)
    }

    private fun putCommand(
        queue: BlockingQueue<Command>, description: String?, listener: MessagingListener?,
        runnable: Runnable, isForeground: Boolean,
    ): Command {
        var retries = 10
        var e: Exception? = null
        while (retries-- > 0) {
            try {
                val command = Command()
                command.listener = listener
                command.runnable = runnable
                command.description = description
                command.isForegroundPriority = isForeground
                queue.put(command)
                return command
            } catch (ie: InterruptedException) {
                SystemClock.sleep(PUT_COMMAND_RETRY_DELAY_MILLIS)
                e = ie
            }
        }
        throw IllegalStateException("Couldn't enqueue command", e)
    }

    fun getBackend(accountId: AccountId): Backend {
        return backendManager.getBackend(accountId)
    }

    /**
     * Returns `null` when the account no longer exists, e.g. when it was removed while the UI or background work
     * still referred to it.
     */
    private fun getBackendOrNull(accountId: AccountId): Backend? {
        if (accountManager.findById(accountId) == null) {
            return null
        }
        return getBackend(accountId)
    }

    fun getLocalStoreOrThrow(accountId: AccountId): LocalStore {
        try {
            return localStoreProvider.getInstance(accountId)
        } catch (e: MessagingException) {
            throw IllegalStateException("Couldn't get LocalStore for account $accountId", e)
        }
    }

    private fun getFolderServerId(accountId: AccountId, folderId: Long): String {
        val messageStore = messageStoreManager.getMessageStore(accountId)
        return checkNotNull(messageStore.getFolderServerId(folderId)) { "Folder not found (ID: $folderId)" }
    }

    private fun getFolderId(accountId: AccountId, folderServerId: String): Long {
        val messageStore = messageStoreManager.getMessageStore(accountId)
        val folderId = messageStore.getFolderId(folderServerId)
        checkNotNull(folderId) { "Folder not found (server ID: $folderServerId)" }
        return folderId
    }

    override fun addListener(listener: MessagingListener) {
        listeners.add(listener)
        refreshListener(listener)
    }

    fun refreshListener(listener: MessagingListener?) {
        if (listener != null) {
            memorizingMessagingListener.refreshOther(listener)
        }
    }

    override fun removeListener(listener: MessagingListener) {
        listeners.remove(listener)
    }

    fun getListeners(listener: MessagingListener?): MutableSet<MessagingListener> {
        if (listener == null) {
            return listeners
        }

        val listenersWithExtra = HashSet(listeners)
        listenersWithExtra.add(listener)
        return listenersWithExtra
    }

    fun suppressMessages(accountId: AccountId, messages: List<LocalMessage>) {
        val cache = MessageListCache.getCache(accountId)
        cache.hideMessages(messages.filterNot { it.folder?.type == FolderType.OUTBOX })
    }

    private fun unsuppressMessages(accountId: AccountId, messages: List<LocalMessage>) {
        val snapshot = messages.toList()
        LocalMessageTransactionCallbacks.runOrDefer(accountId) {
            val cache = MessageListCache.getCache(accountId)
            cache.unhideMessages(snapshot)
        }
    }

    private fun notifyFolderStatusChanged(accountId: AccountId, vararg folderIds: Long) {
        for (listener in listeners) {
            for (folderId in folderIds) {
                LocalMessageTransactionCallbacks.runOrDefer(accountId) {
                    listener.folderStatusChanged(accountId, folderId)
                }
            }
        }
    }

    fun isMessageSuppressed(message: LocalMessage): Boolean {
        val messageId = message.databaseId
        val folderId = message.folder.databaseId

        val cache = MessageListCache.getCache(message.folder.accountId)
        return cache.isMessageHidden(messageId, folderId)
    }

    fun refreshFolderList(accountId: AccountId) {
        put("refreshFolderList", null) { refreshFolderListSynchronous(accountId) }
    }

    fun refreshFolderListSynchronous(accountId: AccountId) {
        tryRefreshFolderList(accountId)
    }

    private fun tryRefreshFolderList(accountId: AccountId): Boolean {
        try {
            if (isAuthenticationProblem(accountId, true)) {
                logger.debug(TAG) { "Authentication will fail. Skip refreshing the folder list." }
                handleAuthenticationFailure(accountId, true)
                return false
            }

            val backend = getBackend(accountId)
            val folderPathDelimiter = backend.refreshFolderList()

            val now = System.currentTimeMillis()
            logger.debug(TAG) { "Folder list successfully refreshed @ ${Date(now)}" }

            // Refreshing the folder list may update the account (e.g. special folders), so only change what is ours
            accountManager.updateSync(accountId) { currentAccount: LegacyAccount ->
                var updatedAccount = currentAccount
                if (!folderPathDelimiter.isNullOrEmpty() &&
                    folderPathDelimiter != currentAccount.folderPathDelimiter
                ) {
                    updatedAccount = updatedAccount.updateFolderDelimiter(folderPathDelimiter)
                }
                updatedAccount.updateLastFolderListRefreshTime(now)
            }
            return true
        } catch (e: Exception) {
            logger.error(TAG, e) { "Could not refresh folder list for account $accountId" }
            handleException(accountId, e)
            return false
        }
    }

    fun searchRemoteMessages(
        accountId: AccountId, folderId: Long, query: String?, requiredFlags: Set<Flag>?,
        forbiddenFlags: Set<Flag>?, listener: MessagingListener?,
    ): Future<*>? {
        logger.info(TAG) { "Starting remote message search" }

        return threadPool.submit {
            searchRemoteMessagesSynchronous(
                accountId,
                folderId,
                query,
                requiredFlags,
                forbiddenFlags,
                listener,
            )
        }
    }

    @VisibleForTesting
    fun searchRemoteMessagesSynchronous(
        accountId: AccountId, folderId: Long, query: String?, requiredFlags: Set<Flag>?,
        forbiddenFlags: Set<Flag>?, listener: MessagingListener?,
    ) {
        val account = accountManager.findById(accountId)

        listener?.remoteSearchStarted(folderId)

        var extraResults: List<String> = ArrayList()
        try {
            if (account == null) throw MessagingException("Account not found")
            val localStore = localStoreProvider.getInstance(accountId)

            val localFolder = localStore.getFolder(folderId)
            if (!localFolder.exists()) {
                throw MessagingException("Folder not found")
            }

            localFolder.open()
            val folderServerId = localFolder.serverId

            val backend = getBackend(accountId)

            val performFullTextSearch = account.isRemoteSearchFullText
            var messageServerIds: List<String> = backend.search(
                folderServerId, query, requiredFlags, forbiddenFlags,
                performFullTextSearch,
            )

            logger.info(TAG) { "Remote search got ${messageServerIds.size} results" }

            // There's no need to fetch messages already completely downloaded
            messageServerIds = localFolder.extractNewMessages(messageServerIds)

            listener?.remoteSearchServerQueryComplete(
                folderId, messageServerIds.size,
                account.remoteSearchNumResults,
            )

            val resultLimit = account.remoteSearchNumResults
            if (resultLimit > 0 && messageServerIds.size > resultLimit) {
                extraResults = messageServerIds.subList(resultLimit, messageServerIds.size)
                messageServerIds = messageServerIds.subList(0, resultLimit)
            }

            loadSearchResultsSynchronous(accountId, messageServerIds, localFolder)
        } catch (e: Exception) {
            if (Thread.currentThread().isInterrupted) {
                logger.info(TAG) { "Remote search was interrupted" }
            } else {
                // Server exceptions can contain the submitted query or account data.
                logger.error(TAG) { "Could not complete remote search" }
                listener?.remoteSearchFailed(null, e.message)
            }
        } finally {
            listener?.remoteSearchFinished(folderId, 0, account?.remoteSearchNumResults ?: 0, extraResults)
        }
    }

    fun loadSearchResults(
        accountId: AccountId, folderId: Long, messageServerIds: List<String>,
        listener: MessagingListener?,
    ) {
        threadPool.execute {
            listener?.enableProgressIndicator(true)
            try {
                val localStore = localStoreProvider.getInstance(accountId)
                val localFolder = localStore.getFolder(folderId)
                if (!localFolder.exists()) {
                    throw MessagingException("Folder not found")
                }

                localFolder.open()

                loadSearchResultsSynchronous(accountId, messageServerIds, localFolder)
            } catch (e: MessagingException) {
                logger.error(TAG, e) { "Exception in loadSearchResults" }
            } finally {
                listener?.enableProgressIndicator(false)
            }
        }
    }

    @Throws(MessagingException::class)
    private fun loadSearchResultsSynchronous(
        accountId: AccountId, messageServerIds: List<String>,
        localFolder: LocalFolder,
    ) {
        val backend = getBackend(accountId)
        val folderServerId = localFolder.serverId

        for (messageServerId in messageServerIds) {
            val localMessage = localFolder.getMessage(messageServerId)

            if (localMessage == null) {
                backend.downloadMessageStructure(folderServerId, messageServerId)
            }
        }
    }

    fun loadMoreMessages(accountId: AccountId, folderId: Long) {
        putBackground("loadMoreMessages", null) { loadMoreMessagesSynchronous(accountId, folderId) }
    }

    fun loadMoreMessagesSynchronous(accountId: AccountId, folderId: Long) {
        val account = accountManager.findById(accountId) ?: return

        val messageStore = messageStoreManager.getMessageStore(accountId)
        val visibleLimit = messageStore.getFolder(folderId, FolderDetailsAccessor::visibleLimit)
        if (visibleLimit == null) {
            logger.verbose(TAG) { "loadMoreMessages($accountId, $folderId): Folder not found" }
            return
        }

        if (visibleLimit > 0) {
            val newVisibleLimit = visibleLimit + account.displayCount
            messageStore.setVisibleLimit(folderId, newVisibleLimit)
        }

        synchronizeMailboxSynchronous(accountId, folderId, false, null, NotificationState())
    }

    /**
     * Start background synchronization of the specified folder.
     */
    fun synchronizeMailbox(
        accountId: AccountId, folderId: Long, notify: Boolean,
        listener: MessagingListener?,
    ) {
        putBackground(
            "synchronizeMailbox",
            listener,
        ) { synchronizeMailboxSynchronous(accountId, folderId, notify, listener, NotificationState()) }
    }

    fun synchronizeMailboxBlocking(accountId: AccountId, folderServerId: String) =
        synchronizeMailboxBlocking(accountId, folderServerId, null)

    internal fun synchronizeMailboxBlocking(accountId: AccountId, folderServerId: String, lifetime: Job?) {
        if (lifetime?.isActive == false) return
        val folderId = getFolderId(accountId, folderServerId)
        try {
            awaitQueuedMailboxSync(
                lifetime,
                enqueue = { putCommand(queuedCommands, "synchronizeMailbox", null, it, false) },
                remove = queuedCommands::remove,
            ) { synchronizeMailboxSynchronous(accountId, folderId, true, null, NotificationState()) }
        } catch (e: InterruptedException) {
            logger.error(TAG, e) { "Interrupted while awaiting mailbox sync" }
        }
    }

    private fun synchronizeMailboxSynchronous(
        accountId: AccountId, folderId: Long, notify: Boolean,
        listener: MessagingListener?, notificationState: NotificationState,
    ): Boolean {
        refreshFolderListIfStale(accountId)

        val backend = getBackend(accountId)
        return syncFolder(accountId, folderId, notify, listener, backend, notificationState)
    }

    private fun refreshFolderListIfStale(accountId: AccountId): Boolean {
        val account = accountManager.findById(accountId) ?: return false

        val lastFolderListRefresh = account.lastFolderListRefreshTime
        val now = System.currentTimeMillis()

        if (lastFolderListRefresh > now || lastFolderListRefresh + FOLDER_LIST_STALENESS_THRESHOLD <= now) {
            logger.debug(TAG) { "Last folder list refresh @ ${Date(lastFolderListRefresh)}. Refreshing now…" }
            return tryRefreshFolderList(accountId)
        }
        logger.debug(TAG) { "Last folder list refresh @ ${Date(lastFolderListRefresh)}. Not refreshing now." }
        return true
    }

    /** A connected app queues inbound work for the exact mailbox admitted by the operation journal. */
    fun synchronizeAccountInbound(account: LegacyAccount) {
        queueAccountRefresh(account, null, null, inboundOnly = true) {}
    }

    fun synchronizeAccountForManualRefresh(
        accountId: AccountId, activeFolderId: Long?, listener: MessagingListener?, onFinished: (Boolean) -> Unit,
    ) {
        val account = accountManager.findById(accountId)
        if (account == null || !account.isFinishedSetup) {
            onFinished(false)
            return
        }
        queueAccountRefresh(account, activeFolderId, listener, inboundOnly = false, onFinished = onFinished)
    }

    private fun queueAccountRefresh(
        account: LegacyAccount, activeFolderId: Long?, listener: MessagingListener?, inboundOnly: Boolean,
        onFinished: (Boolean) -> Unit,
    ) {
        val accountId = account.id
        val mailbox = account.incomingServerSettings.captureIncomingMailboxScope()
        fun isCurrentMailbox(): Boolean = accountManager.findById(accountId)?.let {
            it.isFinishedSetup && mailbox(it.incomingServerSettings)
        } == true

        putBackground("account refresh", listener) {
            var succeeded = false
            try {
                if (!isCurrentMailbox()) return@putBackground
                val metadataRefreshed = refreshFolderListIfStale(accountId)
                if (!isCurrentMailbox()) return@putBackground
                val backend = getBackend(accountId)
                val notificationState = NotificationState()
                val folders = localStoreProvider.getInstance(accountId).getPersonalNamespaces(false)
                var allFoldersSynced = true
                for (folder in folders) {
                    if (!isCurrentMailbox()) return@putBackground
                    if (folder.isLocalOnly || folder.serverId.isNullOrEmpty()) continue
                    if (!folder.enabledForAccountSync && folder.databaseId != activeFolderId) continue
                    try {
                        if (!syncFolder(accountId, folder.databaseId, false, listener, backend, notificationState, inboundOnly)) {
                            allFoldersSynced = false
                        }
                    } catch (e: Exception) {
                        logger.error(TAG, e) { "Could not synchronize account folder" }
                        allFoldersSynced = false
                    }
                }
                succeeded = metadataRefreshed && allFoldersSynced
            } finally {
                onFinished(succeeded)
            }
        }
    }

    private val LocalFolder.enabledForAccountSync get() = isVisible && isSyncEnabled

    private fun syncFolder(
        accountId: AccountId, folderId: Long, notify: Boolean, listener: MessagingListener?,
        backend: Backend,
        notificationState: NotificationState,
        inboundOnly: Boolean = false,
    ): Boolean {
        if (isAuthenticationProblem(accountId, true)) {
            logger.debug(TAG) { "Authentication will fail. Skip synchronizing folder $folderId." }
            handleAuthenticationFailure(accountId, true)
            return false
        }

        var commandException: Exception? = null
        if (!inboundOnly) {
            try {
                processPendingCommandsSynchronous(accountId, folderId)
            } catch (e: Exception) {
                logger.error(TAG, e) { "Failure processing command, but allow message sync attempt" }
                commandException = e
            }
        }

        val localFolder = loadSyncableLocalFolder(accountId, folderId) ?: return false

        val suppressNotifications: Boolean
        if (notify) {
            val messageStore = messageStoreManager.getMessageStore(accountId)
            val lastChecked = messageStore.getFolder(folderId, FolderDetailsAccessor::lastChecked)
            suppressNotifications = lastChecked == null
        } else {
            suppressNotifications = true
        }

        val folderServerId = localFolder.serverId
        val syncConfig = createSyncConfig(accountId, inboundOnly)
        val syncListener =
            ControllerSyncListener(accountId, listener, suppressNotifications, notificationState)

        backend.sync(folderServerId, syncConfig, syncListener)

        if (commandException != null && !syncListener.syncFailed) {
            val rootMessage = commandException.rootCauseMessage
            syncDebugLogger.error("MessagingException", null) { rootMessage.orEmpty() }
            logger.error(TAG) { "Root cause failure in $accountId:$folderServerId was '$rootMessage'" }
            updateFolderStatus(accountId, folderId, rootMessage)
            listener?.synchronizeMailboxFailed(accountId, folderId, rootMessage)
            if (commandException is PendingMailboxChanged) {
                val store = localStoreProvider.getInstance(accountId)
                store.database.execute(true) {
                    for (command in store.pendingCommands.filterIsInstance<PendingFolderMutation>()) {
                        if (command.needsReview && command.affects(folderId) && folderId !in command.reportedFolders.orEmpty()) {
                            command.reportedFolders = command.reportedFolders.orEmpty() + folderId
                            store.replacePendingCommand(command, command)
                        }
                    }
                }
            }
        }
        return !syncListener.syncFailed && commandException == null
    }

    /**
     * Returns `null` when the local folder couldn't be loaded or is a local-only folder, which can't be synced.
     */
    private fun loadSyncableLocalFolder(accountId: AccountId, folderId: Long): LocalFolder? {
        val localFolder: LocalFolder
        try {
            val localStore = localStoreProvider.getInstance(accountId)
            localFolder = localStore.getFolder(folderId)
            localFolder.open()
        } catch (e: MessagingException) {
            syncDebugLogger.error("MessagingException", null) { e.message.orEmpty() }
            logger.error(TAG, e) { "syncFolder: Couldn't load local folder $folderId" }
            return null
        }

        // We can't sync local folders
        return localFolder.takeUnless { it.isLocalOnly }
    }

    private fun createSyncConfig(accountId: AccountId, inboundOnly: Boolean = false): SyncConfig {
        val account = accountManager.findById(accountId)
        requireNotNull(account) { "Account not found for $accountId" }
        return SyncConfig(
            expungePolicy = if (inboundOnly) SyncConfig.ExpungePolicy.MANUALLY else account.expungePolicy.toBackendExpungePolicy(),
            earliestPollDate = null,
            syncRemoteDeletions = account.isSyncRemoteDeletions,
            maximumAutoDownloadMessageSize = account.maximumAutoDownloadMessageSize,
            defaultVisibleLimit = AccountDefaultsProvider.DEFAULT_VISIBLE_LIMIT,
            syncFlags = SYNC_FLAGS,
        )
    }

    private fun updateFolderStatus(accountId: AccountId, folderId: Long, status: String?) {
        val messageStore = messageStoreManager.getMessageStore(accountId)
        messageStore.setStatus(folderId, status)
    }

    fun handleAuthenticationFailure(accountId: AccountId, incoming: Boolean) {
        val account = accountManager.findById(accountId)
        if (account != null && account.shouldMigrateToOAuth) {
            migrateAccountToOAuth(accountId)
        }

        if (featureFlagProvider.provide(GeneratedFeatureFlagKey.DISPLAY_IN_APP_NOTIFICATIONS).isEnabled()) {
            logger.debug(TAG) { "handleAuthenticationFailure: sending in-app notification" }
            val notification =
                createAuthenticationErrorNotification(accountId, incoming)

            if (notification != null) {
                notificationManager.send(notification)
                    .onEach { outcome -> logger.verbose(TAG) { "notificationSender outcome = $outcome" } }
                    .launchIn(notificationScope)
            }
        }

        if (featureFlagProvider
                .provide(GeneratedFeatureFlagKey.USE_NOTIFICATION_SENDER_FOR_SYSTEM_NOTIFICATIONS)
                .isDisabled()
        ) {
            logger.debug(TAG) {
                "handleAuthenticationFailure: sending system notification via old notification controller"
            }
            notificationController.showAuthenticationErrorNotification(accountId, incoming)
        }
    }

    private fun createAuthenticationErrorNotification(
        accountId: AccountId,
        incoming: Boolean,
    ): AuthenticationErrorNotification? {
        val account = accountManager.findById(accountId) ?: return null

        return runBlocking {
            AuthenticationErrorNotification(
                accountId = account.id,
                accountDisplayName = account.profile.name,
                accountNumber = account.accountNumber,
                isIncomingServerError = incoming,
            )
        }
    }

    private fun migrateAccountToOAuth(accountId: AccountId) {
        accountManager.updateSync(accountId) { account: LegacyAccount ->
            val incomingServerSettings = account.incomingServerSettings
                .newAuthenticationType(AuthType.XOAUTH2)
            val outgoingServerSettings = account.outgoingServerSettings
                .newAuthenticationType(AuthType.XOAUTH2)
            account.updateIncomingServerSettings(incomingServerSettings)
                .updateOutgoingServerSettings(outgoingServerSettings)
                .updateShouldMigrateToOAuth(false)
        }
    }

    fun handleException(accountId: AccountId, exception: Exception?) {
        if (exception is AuthenticationFailedException) {
            handleAuthenticationFailure(accountId, true)
        } else {
            notifyUserIfCertificateProblem(accountId, exception, true)
        }
    }

    fun queuePendingCommand(accountId: AccountId, command: PendingCommand) {
        try {
            val transaction = localTransactionState.get()
            check(transaction == null || transaction.accountId == accountId) { "Cross-account transaction is not supported" }
            val localStore = localStoreProvider.getInstance(accountId)
            localStore.addPendingCommand(command)
            if (transaction != null) transaction.pendingCommandInsertions++
        } catch (e: Exception) {
            throw IllegalStateException("Unable to enqueue pending command", e)
        }
    }

    private fun heldActionsFor(accountId: AccountId, reviewer: String? = null): HeldMailActions? {
        if (accountManager.findById(accountId)?.isFinishedSetup != true) return null
        return HeldMailActions(localStoreProvider.getInstance(accountId), reviewer) {
            accountManager.findById(accountId)?.takeIf { it.isFinishedSetup }
        }
    }

    internal fun heldMailActionPage(accountId: AccountId, folderId: Long, afterId: Long, limit: Int, reviewer: String? = null): HeldMailActions.Page? {
        return heldActionsFor(accountId, reviewer)?.page(accountId, folderId, afterId, limit)
    }

    internal fun heldMailActions(accountId: AccountId, folderId: Long): List<HeldMailAction> {
        return heldActionsFor(accountId)?.list(accountId, folderId).orEmpty()
    }

    internal fun discardHeldMailAction(accountId: AccountId, folderId: Long, action: HeldMailAction.Key, reviewer: String? = null): HeldDiscardResult {
        if (action.account != accountId.toString() || action.folder != folderId) {
            return HeldDiscardResult.CHANGED
        }
        return heldActionsFor(accountId, reviewer)?.discard(folderId, action) ?: HeldDiscardResult.CHANGED
    }

    fun processPendingCommands(accountId: AccountId) {
        localTransactionState.get()?.let { transaction ->
            check(transaction.accountId == accountId) { "Cross-account transaction is not supported" }
            transaction.processPending = true
            return
        }
        putBackground("processPendingCommands", null) {
            try {
                processPendingCommandsSynchronous(accountId)
            } catch (me: MessagingException) {
                /*
                 * Ignore any exceptions from the commands. Commands will be processed
                 * on the next round.
                 */
                logger.error(TAG, me) { "processPendingCommands" }
            }
        }
    }

    @Throws(MessagingException::class)
    fun processPendingCommandsSynchronous(accountId: AccountId) = processPendingCommandsSynchronous(accountId, null)

    private fun processPendingCommandsSynchronous(accountId: AccountId, reportingFolder: Long?) {
        val localStore = localStoreProvider.getInstance(accountId)
        var processingCommand: PendingCommand? = null
        var needsReview = false
        try {
            do {
                val queueRewritten = localStore.pendingCommands.any { command ->
                    processingCommand = command
                    if (command is PendingFolderMutation && command.needsReview) {
                        needsReview = needsReview || (reportingFolder != null && command.affects(reportingFolder) &&
                            reportingFolder !in command.reportedFolders.orEmpty())
                        false
                    } else {
                        try {
                            processPendingCommand(localStore, command, accountId)
                        } catch (changed: PendingMailboxChanged) {
                            // Keep the original command and local UID map. Later passes do no network work for this row.
                            check(command is PendingFolderMutation)
                            if (!command.needsReview) {
                                command.needsReview = true
                                command.reviewId = java.util.UUID.randomUUID().toString()
                                localStore.replacePendingCommand(command, command)
                            }
                            needsReview = needsReview || reportingFolder == null || command.affects(reportingFolder)
                            false
                        }
                    }
                }
            } while (queueRewritten)
            if (needsReview) throw PendingMailboxChanged()
        } catch (me: MessagingException) {
            notifyUserIfCertificateProblem(accountId, me, true)
            logger.error(TAG, me) { "Could not process command '$processingCommand'" }
            throw me
        }
    }

    @Throws(MessagingException::class)
    private fun processPendingCommand(localStore: LocalStore, command: PendingCommand, accountId: AccountId): Boolean {
        val commandName = command.commandName
        logger.debug(TAG) { "Processing pending command '$commandName'" }

        /*
         * We specifically do not catch any exceptions here. If a command fails it is
         * most likely due to a server or IO error, and it must be retried before any
         * other command processes. This maintains the order of the commands.
         */
        try {
            if (command is PendingReplace) {
                if (processPendingReplace(command, accountId)) return true
            } else {
                command.execute(this, accountId)
            }

            localStore.removePendingCommand(command)

            logger.debug(TAG) { "Done processing pending command '$commandName'" }
        } catch (me: MessagingException) {
            if (me.isPermanentFailure && command is PendingFolderMutation) throw PendingMailboxChanged()
            if (me.isPermanentFailure) {
                logger.error(TAG, me) {
                    "Failure of command '$commandName' was permanent, removing command from queue"
                }
                localStore.removePendingCommand(command)
            } else {
                throw me
            }
        } catch (e: Exception) {
            if (command is PendingFolderMutation) {
                throw MessagingException("Could not verify or finish the queued mail action", e)
            }
            logger.error(TAG, e) {
                "Unexpected exception with command '$commandName', removing command from queue"
            }
            localStore.removePendingCommand(command)

            if (BuildConfig.FEATURE_DEBUG) {
                throw AssertionError("Unexpected exception while processing pending command", e)
            }
        }
        return false
    }

    /**
     * Process a pending append message command. This command uploads a local message to the server, first checking to
     * be sure that the server message is not newer than the local message. Once the local message is successfully
     * processed it is deleted so that the server message will be synchronized down without an additional copy being
     * created.
     */
    @Throws(MessagingException::class)
    fun processPendingAppend(command: PendingAppend, accountId: AccountId) {
        val localStore = localStoreProvider.getInstance(accountId)
        val folderId = command.folderId
        val localFolder = localStore.getFolder(folderId)
        localFolder.open()
        if (localFolder.isLocalOnly) return

        val folderServerId = localFolder.serverId
        val uid = command.uid

        val localMessage = localFolder.getMessage(uid)
        if (localMessage == null || !localMessage.uid.startsWith(localMessageUidPrefixProvider.get())) {
            // TODO: A message without a local UID should never happen. Throw in debug builds.
            return
        }

        val reconciledDraft = preservePendingDraftOnStorageFailure {
            draftOperations.reconcileSupersededAppend(localStore, localFolder, localMessage, accountId, command)
        }
        if (reconciledDraft) return

        val backend = getBackend(accountId)

        if (localMessage.isSet(Flag.X_REMOTE_COPY_STARTED)) {
            logger.warn(TAG) {
                "Local message with uid ${localMessage.uid} has flag ${Flag.X_REMOTE_COPY_STARTED}  already set, " +
                    "checking for remote message with same message id"
            }

            val messageServerId = backend.findByMessageId(folderServerId, localMessage.messageId)
            if (messageServerId != null) {
                logger.warn(TAG) {
                    "Local message has flag ${Flag.X_REMOTE_COPY_STARTED} already set, and there is a remote message " +
                        "with uid $messageServerId, assuming message was already copied and aborting this copy"
                }

                val oldUid = localMessage.uid
                localMessage.uid = messageServerId
                localFolder.changeUid(localMessage)

                for (l in listeners) {
                    l.messageUidChanged(accountId, folderId, oldUid, localMessage.uid)
                }

                return
            } else {
                logger.warn(TAG) { "No remote message with message-id found, proceeding with append" }
            }
        }

        /*
         * If the message does not exist remotely we just upload it and then
         * update our local copy with the new uid.
         */
        val fp = FetchProfile()
        fp.add(FetchProfile.Item.BODY)
        localFolder.fetch(listOf(localMessage), fp, null)
        val oldUid = localMessage.uid
        localMessage.setFlag(Flag.X_REMOTE_COPY_STARTED, true)

        val messageServerId = backend.uploadMessage(folderServerId, localMessage)

        if (messageServerId == null) {
            // We didn't get the server UID of the uploaded message. Remove the local message now. The uploaded
            // version will be downloaded during the next sync.
            localFolder.destroyMessages(listOf(localMessage))
        } else {
            localMessage.uid = messageServerId
            localFolder.changeUid(localMessage)

            for (l in listeners) {
                l.messageUidChanged(accountId, folderId, oldUid, localMessage.uid)
            }
        }
    }

    fun processPendingReplace(pendingReplace: PendingReplace, accountId: AccountId): Boolean {
        return preservePendingDraftOnStorageFailure {
            draftOperations.processPendingReplace(pendingReplace, accountId)
        }
    }

    private inline fun <T> preservePendingDraftOnStorageFailure(action: () -> T): T {
        return try {
            action()
        } catch (_: SQLiteException) {
            // Pending-command processing normally drops unexpected exceptions. Keep draft replay durable.
            throw MessagingException("Pending draft storage operation failed")
        }
    }

    private fun bindFolderMutation(
        accountId: AccountId, source: Long, command: PendingFolderMutation,
        generation: Long?, destination: Long? = null, account: LegacyAccount = checkNotNull(accountManager.findById(accountId)),
    ) {
        val store = messageStoreManager.getMessageStore(accountId)
        command.mailboxScope = IncomingMailboxScope(account)
        command.sourceServerId = store.getFolderServerId(source)
        command.destinationServerId = destination?.let(store::getFolderServerId)
        command.uidValidity = generation?.takeIf { it > 0 }
        queuePendingCommand(accountId, command)
    }

    private fun localGeneration(accountId: AccountId, folderId: Long): Long? =
        messageStoreManager.getMessageStore(accountId).getFolderExtraNumber(folderId, IMAP_UID_VALIDITY)

    /** Verify locally before submission and before cleanup. The backend verifies the server's selected mailbox. */
    private fun checkedReplayAccount(
        command: PendingFolderMutation, accountId: AccountId, source: Long, destination: Long? = null,
    ): LegacyAccount {
        val account = accountManager.findById(accountId) ?: throw PendingMailboxChanged()
        if (command.mailboxScope?.matches(account) != true) throw PendingMailboxChanged()
        val store = messageStoreManager.getMessageStore(accountId)
        if (command.sourceServerId == null || store.getFolderServerId(source) != command.sourceServerId ||
            (destination != null && (command.destinationServerId == null ||
                store.getFolderServerId(destination) != command.destinationServerId))) throw PendingMailboxChanged()
        if (account.incomingServerSettings.type == Protocols.IMAP) {
            val expected = command.uidValidity ?: throw PendingMailboxChanged()
            if (expected <= 0 || localGeneration(accountId, source) != expected) throw PendingMailboxChanged()
        }
        return account
    }

    private fun replayBackend(
        command: PendingFolderMutation, accountId: AccountId, source: Long, destination: Long? = null,
        journal: ImapTransferJournal? = null,
    ): Backend {
        val account = checkedReplayAccount(command, accountId, source, destination)
        val backend = backendManager.getReplayBackend(account)
        return if (account.incomingServerSettings.type == Protocols.IMAP) backend.forUidValidity(command.uidValidity, journal)
            else backend
    }

    private fun List<LocalMessage>.originalGeneration(): Long? =
        firstOrNull()?.uidValidity?.takeIf { first -> first > 0 && all { it.uidValidity == first } }

    private fun queueMoveOrCopy(
        accountId: AccountId, srcFolderId: Long, destFolderId: Long,
        operation: MoveOrCopyFlavor,
        uidMap: Map<String?, String?>?, generation: Long?, account: LegacyAccount = checkNotNull(accountManager.findById(accountId)),
    ) {
        val command: PendingFolderMutation = when (operation) {
            MoveOrCopyFlavor.MOVE -> PendingMoveOrCopy.create(srcFolderId, destFolderId, false, uidMap)
            MoveOrCopyFlavor.COPY -> PendingMoveOrCopy.create(srcFolderId, destFolderId, true, uidMap)
            MoveOrCopyFlavor.MOVE_AND_MARK_AS_READ -> PendingMoveAndMarkAsRead.create(srcFolderId, destFolderId, uidMap)
        }
        bindFolderMutation(accountId, srcFolderId, command, generation, destFolderId, account)
    }

    @Throws(MessagingException::class)
    fun processPendingMoveOrCopy(command: PendingMoveOrCopy, accountId: AccountId) {
        val srcFolder = command.srcFolderId
        val destFolder = command.destFolderId
        val operation = if (command.isCopy) MoveOrCopyFlavor.COPY else MoveOrCopyFlavor.MOVE

        val newUidMap = command.newUidMap
        val uids = if (newUidMap != null) ArrayList(newUidMap.keys) else command.uids

        if (newUidMap == null) throw PendingMailboxChanged()
        processPendingMoveOrCopy(accountId, srcFolder, destFolder, uids, operation, newUidMap, command)
    }

    @Throws(MessagingException::class)
    fun processPendingMoveAndRead(command: PendingMoveAndMarkAsRead, accountId: AccountId) {
        val srcFolder = command.srcFolderId
        val destFolder = command.destFolderId
        val newUidMap = command.newUidMap
        val uids = ArrayList(newUidMap.keys)

        processPendingMoveOrCopy(
            accountId, srcFolder, destFolder, uids,
            MoveOrCopyFlavor.MOVE_AND_MARK_AS_READ, newUidMap, command,
        )
    }

    @VisibleForTesting
    @Throws(MessagingException::class)
    internal fun processPendingMoveOrCopy(
        accountId: AccountId, srcFolderId: Long, destFolderId: Long, uids: List<String>,
        operation: MoveOrCopyFlavor, newUidMap: Map<String, String>, command: PendingFolderMutation,
    ) {
        requireNotNull(newUidMap)

        val localStore = localStoreProvider.getInstance(accountId)

        if (command.needsReview || (command.transferStarted && command.movedUids == null)) {
            throw PendingMailboxChanged()
        }
        val journal = object : ImapTransferJournal {
            override fun submitting() {
                command.transferStarted = true
                localStore.replacePendingCommand(command, command)
            }

            override fun acknowledgedWithoutFlagTarget() {
                // Older readers also skip held commands if the process exits before the outer replay catch.
                command.needsReview = true
                command.reviewId = java.util.UUID.randomUUID().toString()
                acknowledged(null, emptyMap(), true)
            }

            override fun acknowledged(uidValidity: Long?, mapping: Map<String, String>, withoutUidMap: Boolean) {
                command.transferWithoutUidMap = withoutUidMap
                command.movedUidValidity = uidValidity
                command.movedUids = mapping
                localStore.replacePendingCommand(command, command)
            }
        }
        val backend = replayBackend(command, accountId, srcFolderId, destFolderId, journal)
        val srcFolderServerId = command.sourceServerId
        val destFolderServerId = command.destinationServerId
        val acknowledged = command.movedUids
        val remoteUidMap = if (command.transferWithoutUidMap) emptyMap() else if (acknowledged != null) {
            if (acknowledged.keys != uids.toSet() || acknowledged.values.toSet().size != acknowledged.size ||
                command.movedUidValidity == null) throw PendingMailboxChanged()
            if (operation == MoveOrCopyFlavor.MOVE_AND_MARK_AS_READ && acknowledged.isNotEmpty()) {
                val account = accountManager.findById(accountId) ?: throw PendingMailboxChanged()
                if (command.mailboxScope?.matches(account) != true) throw PendingMailboxChanged()
                backendManager.getReplayBackend(account).forUidValidity(command.movedUidValidity ?: throw PendingMailboxChanged())
                    .setFlag(destFolderServerId, acknowledged.values.toList(), Flag.SEEN, true)
            }
            acknowledged
        } else when (operation) {
            MoveOrCopyFlavor.COPY -> backend.copyMessages(srcFolderServerId, destFolderServerId, uids)
            MoveOrCopyFlavor.MOVE -> backend.moveMessages(srcFolderServerId, destFolderServerId, uids)
            MoveOrCopyFlavor.MOVE_AND_MARK_AS_READ -> backend.moveMessagesAndMarkAsRead(srcFolderServerId, destFolderServerId, uids)
        }.orEmpty()

        runLocalMessageTransaction(accountId) {
            checkedReplayAccount(command, accountId, srcFolderId, destFolderId)
            command.movedUidValidity?.let { assigned ->
                val current = localGeneration(accountId, destFolderId)
                if (current != null && current != assigned) throw PendingMailboxChanged()
            }
            val localSourceFolder = localStore.getFolder(srcFolderId).also { it.open() }
            val localDestFolder = localStore.getFolder(destFolderId).also { it.open() }
            if (operation != MoveOrCopyFlavor.COPY) {
                destroyPlaceholderMessages(localSourceFolder, uids)
            }

            // Update local messages (that currently have local UIDs) with new server IDs
            for (uid in uids) {
                val localUid = newUidMap[uid]
                val newUid = remoteUidMap[uid]

                // Skip if the local message no longer exists
                val localMessage = localDestFolder.getMessage(localUid) ?: continue

                if (newUid != null) {
                    // Update local message with new server ID
                    localMessage.uid = newUid
                    localDestFolder.changeUid(localMessage)
                    LocalMessageTransactionCallbacks.runOrDefer(accountId) {
                        for (listener in listeners) listener.messageUidChanged(accountId, destFolderId, localUid, newUid)
                    }
                } else {
                    // New server ID wasn't provided. Remove local message.
                    localMessage.destroy()
                }
            }
        }
    }

    @Throws(MessagingException::class)
    fun destroyPlaceholderMessages(localFolder: LocalFolder, uids: List<String>) {
        for (uid in uids) {
            val placeholderMessage = localFolder.getMessage(uid) ?: continue

            if (placeholderMessage.isSet(Flag.DELETED)) {
                placeholderMessage.destroy()
            } else {
                logger.warn(TAG) {
                    "Expected local message $uid in folder ${localFolder.serverId} to be a placeholder, but DELETE " +
                        "flag wasn't set"
                }

                if (BuildConfig.FEATURE_DEBUG) {
                    throw AssertionError("Placeholder message must have the DELETED flag set")
                }
            }
        }
    }

    private fun queueSetFlag(
        accountId: AccountId,
        folderId: Long,
        newState: Boolean,
        flag: Flag,
        uids: List<String>?, generation: Long?, account: LegacyAccount = checkNotNull(accountManager.findById(accountId)),
    ) {
        val command = PendingSetFlag.create(folderId, newState, flag, uids)
        bindFolderMutation(accountId, folderId, command, generation, account = account)
    }

    /**
     * Processes a pending mark read or unread command.
     */
    @Throws(MessagingException::class)
    fun processPendingSetFlag(command: PendingSetFlag, accountId: AccountId) {
        val backend = replayBackend(command, accountId, command.folderId)
        backend.setFlag(command.sourceServerId, command.uids, command.flag, command.newState)
    }

    private fun queueDelete(accountId: AccountId, folderId: Long, uids: List<String>?, generation: Long?, account: LegacyAccount) {
        bindFolderMutation(accountId, folderId, PendingDelete.create(folderId, uids), generation, account = account)
    }

    @Throws(MessagingException::class)
    fun processPendingDelete(command: PendingDelete, accountId: AccountId) {
        val folderId = command.folderId
        val backend = replayBackend(command, accountId, folderId)
        backend.deleteMessages(command.sourceServerId, command.uids)
        val localStore = localStoreProvider.getInstance(accountId)
        localStore.database.execute(true) {
            checkedReplayAccount(command, accountId, folderId)
            val localFolder = localStore.getFolder(folderId).also { it.open() }
            destroyPlaceholderMessages(localFolder, command.uids)
        }
    }

    private fun queueExpunge(accountId: AccountId, folderId: Long, generation: Long?, account: LegacyAccount) {
        val command = PendingExpunge.create(folderId)
        bindFolderMutation(accountId, folderId, command, generation, account = account)
    }

    @Throws(MessagingException::class)
    fun processPendingExpunge(command: PendingExpunge, accountId: AccountId) {
        replayBackend(command, accountId, command.folderId).expunge(command.sourceServerId)
    }

    @Throws(MessagingException::class)
    fun processPendingMarkAllAsRead(command: PendingMarkAllAsRead, accountId: AccountId) {
        val folderId = command.folderId
        val localStore = localStoreProvider.getInstance(accountId)
        val localFolder = localStore.getFolder(folderId)
        localStore.database.execute(true) {
            localFolder.open()
            if (command.localOnly) {
                if (!localFolder.isLocalOnly || localFolder.serverId != command.sourceServerId) throw PendingMailboxChanged()
            } else {
                checkedReplayAccount(command, accountId, folderId)
            }
            for (message in localFolder.getMessages(false)) {
                if (!message.isSet(Flag.SEEN)) message.setFlag(Flag.SEEN, true)
            }
        }
        for (listener in listeners) listener.folderStatusChanged(accountId, folderId)
        if (!command.localOnly) {
            val backend = replayBackend(command, accountId, folderId)
            if (backend.supportsFlags) backend.markAllAsRead(command.sourceServerId)
        }
    }

    fun markAllMessagesRead(accountId: AccountId, folderId: Long) {
        val command = PendingMarkAllAsRead.create(folderId)
        command.localOnly = localStoreProvider.getInstance(accountId).getFolder(folderId).also { it.open() }.isLocalOnly
        bindFolderMutation(accountId, folderId, command, localGeneration(accountId, folderId))
        processPendingCommands(accountId)
    }

    fun setFlag(
        accountId: AccountId, messageIds: List<Long>, flag: Flag,
        newState: Boolean,
    ) {
        queueFlagWrite(accountId, messageIds, flag, newState, threadedList = false)
    }

    fun setFlagForThreads(
        accountId: AccountId, threadRootIds: List<Long>,
        flag: Flag, newState: Boolean,
    ) {
        queueFlagWrite(accountId, threadRootIds, flag, newState, threadedList = true)
    }

    private fun queueFlagWrite(accountId: AccountId, ids: List<Long>, flag: Flag, newState: Boolean, threadedList: Boolean) {
        val targetIds = ids.toList()
        val cache = MessageListCache.getCache(accountId)
        val complete = if (threadedList) {
            cache.setFlagForThreads(targetIds, flag, newState)
        } else {
            cache.setFlagForMessages(targetIds, flag, newState)
        }

        try {
            putBackground(if (threadedList) "setFlagForThreads" else "setFlag", null) {
                setFlagSynchronous(accountId, targetIds, flag, newState, threadedList, complete)
            }
        } catch (e: RuntimeException) {
            complete()
            cache.notifyChange()
            throw e
        }
    }

    private fun setFlagSynchronous(
        accountId: AccountId, ids: List<Long>,
        flag: Flag, newState: Boolean, threadedList: Boolean, complete: () -> Unit,
    ) {
        val localStore: LocalStore
        var persisted = false
        try {
            localStore = localStoreProvider.getInstance(accountId)
            if (threadedList) {
                localStore.setFlagForThreads(ids, flag, newState)
            } else {
                localStore.setFlag(ids, flag, newState)
            }
            persisted = true
        } catch (e: MessagingException) {
            logger.error(TAG, e) { "Couldn't set flags in local database" }
            return
        } finally {
            complete()
            if (!persisted) MessageListCache.getCache(accountId).notifyChange()
        }

        // Read folder ID and UID of messages from the database
        val folderMap: Map<Long, List<String>>
        val generations = mutableMapOf<Long, Long>()
        try {
            folderMap = localStore.getFolderIdsAndUids(ids, threadedList, generations)
        } catch (e: MessagingException) {
            logger.error(TAG, e) { "Couldn't get folder name and UID of messages" }
            return
        }

        // Local counts are committed even when resolving a backend fails.
        notifyFolderStatusChanged(accountId, *folderMap.keys.toLongArray())

        val accountSupportsFlags = supportsFlags(accountId)

        // Loop over all folders
        for (entry in folderMap.entries) {
            val folderId = entry.key
            val uids = entry.value

            if (flag == Flag.SEEN && newState) {
                cancelNotificationsForMessages(accountId, folderId, uids)
            }

            if (accountSupportsFlags) {
                val localFolder = localStore.getFolder(folderId)
                try {
                    localFolder.open()
                    if (!localFolder.isLocalOnly) {
                        // Send flag change to server
                        queueSetFlag(accountId, folderId, newState, flag, uids, generations[folderId])
                        processPendingCommands(accountId)
                    }
                } catch (e: MessagingException) {
                    logger.error(TAG, e) { "Couldn't open folder. Account: $accountId, folder ID: $folderId" }
                }
            }
        }
    }

    private fun cancelNotificationsForMessages(accountId: AccountId, folderId: Long, uids: List<String>) {
        for (uid in uids) {
            val messageReference = MessageReference(accountId, folderId, uid)
            notificationController.removeNewMailNotification(accountId, messageReference)
        }
    }

    /**
     * Set or remove a flag for a set of messages in a specific folder.
     *
     * The [Message] objects passed in are updated to reflect the new flag state.
     */
    fun setFlag(
        accountId: AccountId, folderId: Long, messages: List<LocalMessage>, flag: Flag,
        newState: Boolean,
    ) {
        // TODO: Put this into the background, but right now some callers depend on the message
        //       objects being modified right after this method returns.
        try {
            val localStore = localStoreProvider.getInstance(accountId)
            val localFolder = localStore.getFolder(folderId)
            localFolder.open()

            // Update the messages in the local store
            localFolder.setFlags(messages, setOf(flag), newState)

            notifyFolderStatusChanged(accountId, folderId)

            // Handle the remote side
            if (supportsFlags(accountId) && !localFolder.isLocalOnly) {
                val uids = getUidsFromMessages(messages)
                queueSetFlag(accountId, folderId, newState, flag, uids, messages.originalGeneration())
                processPendingCommands(accountId)
            }
        } catch (me: MessagingException) {
            throw IllegalStateException("Error setting flag", me)
        }
    }

    /**
     * Set or remove a flag for a message referenced by message UID.
     */
    fun setFlag(accountId: AccountId, folderId: Long, uid: String?, flag: Flag, newState: Boolean) {
        try {
            val localStore = localStoreProvider.getInstance(accountId)
            val localFolder = localStore.getFolder(folderId)
            localFolder.open()

            val message = localFolder.getMessage(uid)
            if (message != null) {
                setFlag(accountId, folderId, listOf(message), flag, newState)
            }
        } catch (me: MessagingException) {
            throw IllegalStateException("Error setting flag", me)
        }
    }

    fun loadMessageRemotePartial(
        accountId: AccountId, folderId: Long, uid: String,
        listener: MessagingListener?,
    ) {
        put(
            "loadMessageRemotePartial",
            listener,
        ) { loadMessageRemoteSynchronous(accountId, folderId, uid, listener, true) }
    }

    fun isRemoteDownloadUid(uid: String): Boolean = uid.isNotBlank() && !uid.startsWith(localMessageUidPrefixProvider.get())

    /** Queue a fixed remote target. Recheck the local binding after dequeue and before provider I/O. */
    fun enqueueBoundMessageDownload(
        accountId: AccountId, folderId: Long, messageId: Long, rootId: Long, generation: String, folderServerId: String, uid: String,
        imapUidValidity: Long?, stillCurrent: () -> Boolean,
    ) {
        require(isRemoteDownloadUid(uid))
        putBackground("downloadCompleteMessage", null) {
            val backend = getBackend(accountId)
            if (stillCurrent()) runBlocking(Dispatchers.IO) {
                backend.fetchBoundCompleteMessage(folderServerId, uid, imapUidValidity) { message ->
                    check(message.uid == uid)
                    val data = saveMessageDataCreator.createSaveMessageData(message, MessageDownloadState.FULL)
                    messageStoreManager.getMessageStore(accountId)
                        .replaceDownloadedMessage(folderId, uid, messageId, rootId, generation, data, stillCurrent)
                }
            }
        }
    }

    //TODO: Fix the callback mess. See GH-782
    fun loadMessageRemote(accountId: AccountId, folderId: Long, uid: String, listener: MessagingListener?) {
        put(
            "loadMessageRemote",
            listener,
        ) { loadMessageRemoteSynchronous(accountId, folderId, uid, listener, false) }
    }

    private fun loadMessageRemoteSynchronous(
        accountId: AccountId, folderId: Long, messageServerId: String,
        listener: MessagingListener?, loadPartialFromSearch: Boolean,
    ) {
        try {
            require(!messageServerId.startsWith(localMessageUidPrefixProvider.get())) {
                "Must not be called with a local UID"
            }

            val folderServerId = getFolderServerId(accountId, folderId)

            val backend = getBackend(accountId)

            if (loadPartialFromSearch) {
                val syncConfig = createSyncConfig(accountId)
                backend.downloadMessage(syncConfig, folderServerId, messageServerId)
            } else {
                backend.downloadCompleteMessageBlocking(Dispatchers.IO, folderServerId, messageServerId)
            }

            StorageQuotaMaintenance.interactiveDownloadCompleted()
            for (l in getListeners(listener)) {
                l.loadMessageRemoteFinished(accountId, folderId, messageServerId)
            }
        } catch (e: Exception) {
            for (l in getListeners(listener)) {
                l.loadMessageRemoteFailed(accountId, folderId, messageServerId, e)
            }

            notifyUserIfCertificateProblem(accountId, e, true)
            logger.error(TAG, e) { "Error while loading remote message" }
            syncDebugLogger.error("MessagingException", null) { "Error while loading remote message" }
        }
    }

    @Throws(MessagingException::class)
    fun loadDraftForEditing(accountId: AccountId, folderId: Long, uid: String): LocalMessage {
        if (accountManager.findById(accountId)?.draftsFolderId != folderId) return loadMessage(accountId, folderId, uid)

        val localStore = localStoreProvider.getInstance(accountId)
        return localStore.database.execute(true) {
            val message = loadMessage(localStore, folderId, uid)
            if (!message.isSet(Flag.X_DOWNLOADED_FULL) || message.isSet(Flag.DELETED) ||
                MessageExtractor.hasMissingParts(message)
            ) return@execute message

            message.loadedDraftRevision = messageSourceGeneration(accountId, folderId, message, create = true)
            message
        }
    }

    /** Account-local token invalidated by database triggers before a message or MIME row can be reused. */
    fun messageSourceGeneration(accountId: AccountId, folderId: Long, message: LocalMessage, create: Boolean): String? =
        localStoreProvider.getInstance(accountId).database.execute(create) { db ->
            val args = arrayOf(message.databaseId.toString(), message.messagePartId.toString(), folderId.toString(), message.uid)
            val query = """
                SELECT r.revision FROM messages m
                LEFT JOIN compose_draft_revision r ON r.draft_id = m.id AND r.root = m.message_part_id
                WHERE m.id = ? AND m.message_part_id = ? AND m.folder_id = ? AND m.uid = ?
                  AND m.deleted = 0 AND m.empty = 0
            """.trimIndent()
            val existing = db.rawQuery(query, args).use {
                if (!it.moveToFirst()) return@execute null
                it.getString(0)
            }
            // Two readers of the same revision share the token. MIME mutations invalidate it in SQLite.
            if (existing != null || !create) return@execute existing
            java.util.UUID.randomUUID().toString().also { revision ->
                db.execSQL(
                    "INSERT INTO compose_draft_revision(draft_id, root, revision) VALUES (?, ?, ?)",
                    arrayOf<Any>(message.databaseId, message.messagePartId, revision),
                )
            }
        }

    @Throws(MessagingException::class)
    fun loadMessage(accountId: AccountId, folderId: Long, uid: String?): LocalMessage {
        return loadMessage(localStoreProvider.getInstance(accountId), folderId, uid)
    }

    private fun loadMessage(localStore: LocalStore, folderId: Long, uid: String?): LocalMessage {
        val localFolder = localStore.getFolder(folderId)
        localFolder.open()

        val message = localFolder.getMessage(uid)
        if (message == null || message.databaseId == 0L) {
            val folderName = localFolder.name
            throw IllegalArgumentException("Message not found: folder=$folderName, uid=$uid")
        }

        val fp = FetchProfile()
        fp.add(FetchProfile.Item.BODY)
        localFolder.fetch(listOf(message), fp, null)

        return message
    }

    /** Read the selected envelope and inline MIME coherently before the reader binds either one. */
    @Throws(MessagingException::class)
    fun loadSelectedReaderMessage(accountId: AccountId, folderId: Long, uid: String, isCurrent: () -> Boolean): LocalMessage {
        fun checkCurrent() {
            if (!isCurrent()) throw CancellationException("Selected reader closed")
        }
        checkCurrent()
        val folder = localStoreProvider.getInstance(accountId).getFolder(folderId)
        folder.open()
        repeat(2) {
            checkCurrent()
            val message = folder.getReaderMessage(uid)
            if (message == null || message.databaseId == 0L) throw MessagingException("Selected message unavailable")
            checkCurrent()
            if (folder.fetchReaderBody(message)) {
                checkCurrent()
                return message
            }
        }
        throw MessagingException("Selected message changed during both reads")
    }

    @Throws(MessagingException::class)
    fun loadMessageMetadata(accountId: AccountId, folderId: Long, uid: String?): LocalMessage {
        val localStore = localStoreProvider.getInstance(accountId)
        val localFolder = localStore.getFolder(folderId)
        localFolder.open()

        val message = localFolder.getMessage(uid)
        if (message == null || message.databaseId == 0L) {
            val folderName = localFolder.name
            throw IllegalArgumentException("Message not found: folder=$folderName, uid=$uid")
        }

        val fp = FetchProfile()
        fp.add(FetchProfile.Item.ENVELOPE)
        localFolder.fetch(listOf(message), fp, null)

        return message
    }

    fun markMessageAsOpened(accountId: AccountId, message: LocalMessage) {
        threadPool.execute {
            notificationController.removeNewMailNotification(
                accountId,
                message.makeMessageReference()
            )
        }

        if (accountManager.findById(accountId) == null) return

        val id = message.databaseId
        val pendingRead = MessageListCache.getCache(accountId).getFlagForMessage(id, Flag.SEEN)
        if (message.isSet(Flag.SEEN) && pendingRead != false) {
            // Metadata may have loaded before a manual unread finished. Check in the same queue as flag writes.
            putBackground("verifyOpenedMessageRead", null) {
                if (localStoreProvider.getInstance(accountId).isMessageUnread(id)) {
                    setFlagSynchronous(accountId, listOf(id), Flag.SEEN, true, threadedList = false) {}
                }
            }
        } else {
            setMessageRead(accountId, message, true)
        }
    }

    /** Keeps the active reader in sync while opening and explicit read changes commit in order. */
    fun setMessageRead(accountId: AccountId, message: LocalMessage, read: Boolean) {
        try {
            message.setFlagInternal(Flag.SEEN, read)
        } catch (e: MessagingException) {
            logger.error(TAG, e) { "Error updating message read state" }
        }
        setFlag(accountId, listOf(message.databaseId), Flag.SEEN, read)
    }

    fun clearNewMessages(accountId: AccountId) {
        put("clearNewMessages", null) { clearNewMessagesBlocking(accountId) }
    }

    private fun clearNewMessagesBlocking(accountId: AccountId) {
        val messageStore = messageStoreManager.getMessageStore(accountId)
        messageStore.clearNewMessageState()
    }

    /** A previously rendered row can outlive automatic cache removal. Only refetch that exact stored part. */
    internal fun isStoredAttachmentMissing(part: LocalPart): Boolean {
        val message = part.message
        val store = localStoreProvider.existingInstance(part.accountId) ?: return false
        return try {
            store.database.execute(false) { db ->
                val sql = "SELECT 1 FROM message_parts p JOIN messages m ON m.message_part_id = p.root " +
                    "WHERE p.id = ? AND p.data_location = ? AND m.id = ? AND m.uid = ? AND m.folder_id = ? " +
                    "AND m.message_part_id = ? AND m.deleted = 0 AND m.empty = 0"
                val args = arrayOf(part.partId.toString(), DataLocation.MISSING.toString(), message.databaseId.toString(),
                    message.uid, message.folder.databaseId.toString(), message.messagePartId.toString())
                db.rawQuery(sql, args).use { it.moveToFirst() }
            }
        } catch (_: MessagingException) {
            false
        } catch (_: android.database.SQLException) {
            false
        }
    }

    fun loadAttachment(
        accountId: AccountId, message: LocalMessage, part: Part,
        listener: MessagingListener?,
    ) {
        put("loadAttachment", listener) {
            try {
                val folderServerId = message.folder.serverId

                val localStore = localStoreProvider.getInstance(accountId)
                val localFolder = localStore.getFolder(folderServerId)

                val bodyFactory = ProgressBodyFactory(
                    object : ProgressBodyFactory.ProgressListener {
                        override fun updateProgress(progress: Int) {
                            for (progressListener in getListeners(listener)) {
                                progressListener.updateProgress(progress)
                            }
                        }
                    },
                )

                val backend = getBackend(accountId)
                backend.fetchPart(folderServerId, message.uid, part, bodyFactory)

                localFolder.addPartToMessage(message, part)
                StorageQuotaMaintenance.downloaded()

                for (l in getListeners(listener)) {
                    l.loadAttachmentFinished(accountId, message, part)
                }
            } catch (me: MessagingException) {
                logger.verbose(TAG, me) { "Exception loading attachment" }

                for (l in getListeners(listener)) {
                    l.loadAttachmentFailed(accountId, message, part, me.message)
                }
                notifyUserIfCertificateProblem(accountId, me, true)
            }
        }
    }

    /**
     * Stores the given message in the Outbox and starts a sendPendingMessages command to attempt to send the message.
     */
    fun sendMessage(
        accountId: AccountId, message: Message, plaintextSubject: String?,
        listener: MessagingListener?,
    ): Boolean {
        try {
            queueMessageForSending(accountId, message, plaintextSubject)
        } catch (e: Exception) {
            logger.error(TAG, e) { "Unable to queue message in Outbox" }
            return false
        }
        // The Outbox transaction has committed. A later scan can deliver it if scheduling fails.
        try {
            sendPendingMessages(accountId, listener)
        } catch (e: Exception) {
            logger.warn(TAG, e) { "Message queued but delivery scheduling failed" }
        }
        return true
    }

    fun saveComposerDraft(accountId: AccountId, message: Message, draftId: Long?, subject: String?, revision: String): Long? =
        runLocalMessageTransaction(accountId) {
            val savedId = checkNotNull(saveDraft(accountId, message, draftId, subject)) { "Draft was not saved" }
            localStoreProvider.getInstance(accountId).database.execute(true) { db ->
                db.execSQL("INSERT OR REPLACE INTO compose_draft_revision(draft_id,root,revision) SELECT id,message_part_id,? FROM messages WHERE id = ?",
                    arrayOf<Any>(revision, savedId))
            }
            savedId
        }

    /** Account database work. Callers run these methods off the UI thread. */
    fun composerRecovery(accountId: AccountId, actionId: String?, draftId: Long? = null, sessionId: String? = null): List<ComposeAction> =
        localStoreProvider.getInstance(accountId).database.execute(false) { db ->
            val store = ComposeActionStore(db)
            val previous = actionId?.let(store::find)
            when {
                previous?.queued == true -> listOf(previous)
                else -> (store.unresolved() + listOfNotNull(store.acknowledged(draftId, sessionId))).distinctBy { it.id }
            }
        }

    fun prepareComposerSend(accountId: AccountId, actionId: String, sessionId: String, draftId: Long?, draftRevision: String? = null): ComposeAction {
        val account = checkNotNull(accountManager.findById(accountId)) { "Composer account is unavailable" }
        return localStoreProvider.getInstance(accountId).database.execute(true) { db ->
            ComposeActionStore(db).prepare(actionId, sessionId, draftId, draftRevision, account.draftsFolderId)
        }
    }

    fun retireComposerSend(accountId: AccountId, actionId: String, sessionId: String): Boolean =
        localStoreProvider.getInstance(accountId).database.execute(true) { db -> ComposeActionStore(db).retire(actionId, sessionId) }

    fun releaseComposerReceipt(accountId: AccountId, actionId: String): Boolean =
        localStoreProvider.getInstance(accountId).database.execute(true) { db -> ComposeActionStore(db).release(actionId) }

    /** A separate post-commit transaction. Never unlink draft attachment files inside a rollbackable writer. */
    fun finishComposerSend(accountId: AccountId, actionId: String): Boolean = runLocalMessageTransaction(accountId) {
        val localStore = localStoreProvider.getInstance(accountId)
        val account = accountManager.findById(accountId) ?: return@runLocalMessageTransaction false
        localStore.database.execute(true) { db ->
            val store = ComposeActionStore(db)
            val action = store.find(actionId) ?: return@execute false
            if (action.state == "done" || action.state == "released") return@execute true
            if (!action.queued) return@execute false
            store.unchangedDraft(actionId)?.let { (folderId, uid) ->
                if (folderId == account.draftsFolderId) {
                    if (localStore.pendingCommands.any { command ->
                        when (command) {
                            is PendingAppend -> command.folderId == folderId && command.uid == uid
                            is MessagingControllerCommands.PendingReplace ->
                                command.folderId == folderId && command.uploadMessageId == action.draftId
                            else -> false
                        }
                    }) return@execute false // Keep the draft until its append and any predecessor replacement debt is settled.
                    val folder = localStore.getFolder(folderId)
                    folder.open()
                    // Keep the MIME tree until ordinary store maintenance removes the tombstone.
                    db.execSQL("UPDATE messages SET deleted = 1, empty = 1 WHERE id = ?", arrayOf(action.draftId))
                    if (!uid.startsWith(localMessageUidPrefixProvider.get()) && !folder.isLocalOnly) {
                        queueRemoteDelete(accountId, account, getBackend(accountId), folder, account.trashFolderId,
                            listOf(uid), null, doNotMoveToTrashFolder = true, generation = localGeneration(accountId, folderId))
                    }
                    notifyFolderStatusChanged(accountId, folderId)
                }
            }
            store.finish(actionId)
        }
    }

    /** Existing app/MCP sendMessage overloads intentionally retain their own enqueue contracts. */
    fun queueComposerSend(accountId: AccountId, actionId: String, sessionId: String, message: Message, plaintextSubject: String?): Boolean {
        val localStore = localStoreProvider.getInstance(accountId)
        return runLocalMessageTransaction(accountId) {
            localStore.database.execute(true) { db ->
                val store = ComposeActionStore(db)
                val action = store.find(actionId) ?: return@execute false
                if (action.session != sessionId) return@execute false
                if (action.queued) return@execute true
                if (action.state != "prepared") return@execute false
                val messageId = queueMessageForSending(accountId, message, plaintextSubject)
                store.acknowledge(actionId, messageId)
                LocalMessageTransactionCallbacks.runOrDefer(accountId) {
                    try {
                        sendPendingMessages(accountId, null)
                    } catch (e: Exception) {
                        logger.warn(TAG, e) { "Message queued but delivery scheduling failed" }
                    }
                }
                true
            }
        }
    }

    /** Saves to the normal Outbox. The caller schedules delivery after its transaction commits. */
    fun queueMessageForSending(accountId: AccountId, message: Message, plaintextSubject: String?): Long {
        val localStore = localStoreProvider.getInstance(accountId)
        return runLocalMessageTransaction(accountId) {
            val outboxFolderId = app.smallthings.email.legacy.mailstore.folder.OutboxFolderStorage
                .getOrCreate(localStore, createIfMissing = true)
            message.setFlag(Flag.SEEN, true)
            val messageStore = messageStoreManager.getMessageStore(accountId)
            val messageData = saveMessageDataCreator.createSaveMessageData(
                message, MessageDownloadState.FULL, plaintextSubject,
            )
            val messageId = messageStore.saveLocalMessage(outboxFolderId, messageData, null)
            localStore.outboxStateRepository.initializeOutboxState(messageId)
            messageId
        }
    }

    /**
     * Joins the same SQLite transaction used by normal draft, flag, move and delete writes.
     * Only local work belongs here. Remote pending-command processing starts after the outer commit.
     */
    fun <T> runLocalMessageTransaction(accountId: AccountId, action: () -> T): T {
        val localStore = localStoreProvider.getInstance(accountId)
        localTransactionState.get()?.let { current ->
            check(current.accountId == accountId) { "Cross-account transaction is not supported" }
            return localStore.database.execute(true) { action() }
        }
        check(!localStore.database.execute(false) { it.inTransaction() }) {
            "Local message transaction must own the outer SQLite transaction"
        }
        val transaction = LocalTransactionState(accountId)
        val callbacks = LocalMessageTransactionCallbacks.begin(accountId)
        localTransactionState.set(transaction)
        val result = try {
            localStore.database.execute(true) { action() }
        } finally {
            localTransactionState.remove()
            LocalMessageTransactionCallbacks.end(callbacks)
        }
        // SQLite has committed and released its locks. Notification repositories and listeners
        // can take their own locks and query the store without reversing the normal lock order.
        // Callback failures cannot roll back the committed mutation or justify replaying it.
        for (callback in callbacks.callbacks) {
            try {
                callback.run()
            } catch (_: Exception) {
                logger.warn(TAG) { "Local change callback failed after commit" }
            }
        }
        if (transaction.processPending) {
            // The local transaction has committed. A scheduling failure must not trigger a replay.
            try {
                processPendingCommands(accountId)
            } catch (_: Exception) {
                logger.warn(TAG) { "Pending commands remain queued after scheduling failed" }
            }
        }
        return result
    }

    internal data class LocalActionResult<T>(val value: T, val queued: Boolean)

    /** Called inside the owning transaction. Its result may be published only after that transaction commits. */
    internal fun <T> trackPendingCommandEnqueue(accountId: AccountId, action: () -> T): LocalActionResult<T> {
        val transaction = checkNotNull(localTransactionState.get())
        check(transaction.accountId == accountId) { "Cross-account transaction is not supported" }
        val before = transaction.pendingCommandInsertions
        val value = action()
        return LocalActionResult(value, transaction.pendingCommandInsertions != before)
    }

    enum class LocalMessageAction { MOVE, COPY, SPAM, ARCHIVE, TRASH, PERMANENT_DELETE }

    /** Synchronous bridge to the existing mail actions, for callers with a guarded local transaction. */
    fun applyLocalMessageAction(
        accountId: AccountId,
        folderId: Long,
        uid: String,
        action: LocalMessageAction,
        destinationFolderId: Long? = null,
    ): Long? {
        val account = accountManager.findById(accountId) ?: error("Account unavailable")
        val messageStore = messageStoreManager.getMessageStore(accountId)
        val (sourceType, sourceLocalOnly) = messageStore.getFolder(folderId) { it.type to it.isLocalOnly } ?: error("Folder unavailable")
        check(sourceType != app.smallthings.email.legacy.mail.FolderType.OUTBOX) { "Outbox action not supported" }
        val message = loadMessageMetadata(accountId, folderId, uid)
        val reference = message.makeMessageReference()
        val destinationIds = when (action) {
            LocalMessageAction.MOVE -> {
                val destination = kotlin.requireNotNull(destinationFolderId)
                check(isMoveCapable(accountId) && isMoveCapable(reference)) { "Message cannot be moved" }
                requireRemoteTransferFolder(messageStore, folderId)
                requireRemoteTransferFolder(messageStore, destination)
                if (destination != folderId) {
                    moveOrCopyMessageSynchronous(accountId, folderId, listOf(message), destination, MoveOrCopyFlavor.MOVE)
                } else return message.databaseId
            }
            LocalMessageAction.COPY, LocalMessageAction.SPAM -> {
                val isCopy = action == LocalMessageAction.COPY
                val destination = if (isCopy) {
                    kotlin.requireNotNull(destinationFolderId)
                } else {
                    val spamFolderId = kotlin.requireNotNull(account.spamFolderId)
                    check(destinationFolderId == spamFolderId) { "Spam folder changed" }
                    spamFolderId
                }
                requireRemoteTransferFolder(messageStore, folderId)
                val target = requireRemoteTransferFolder(messageStore, destination)
                if (!isCopy) {
                    check(target !in setOf(FolderType.TRASH, FolderType.DRAFTS) && destination != account.trashFolderId && destination != account.draftsFolderId) {
                        "Spam folder is not suitable"
                    }
                }
                if (destination != folderId) {
                    val operation = if (isCopy) {
                        check(isCopyCapable(accountId) && isCopyCapable(reference)) { "Message cannot be copied" }
                        MoveOrCopyFlavor.COPY
                    } else {
                        check(isMoveCapable(accountId) && isMoveCapable(reference)) { "Message cannot be moved" }
                        MoveOrCopyFlavor.MOVE
                    }
                    moveOrCopyMessageSynchronous(accountId, folderId, listOf(message), destination, operation)
                } else return message.databaseId
            }
            LocalMessageAction.ARCHIVE -> {
                val destination = account.archiveFolderId ?: error("Archive folder unavailable")
                check(destination != account.trashFolderId && destination != account.draftsFolderId) {
                    "Archive folder is not suitable"
                }
                val type = messageStore.getFolder(destination) { it.type } ?: error("Folder unavailable")
                check(type !in setOf(app.smallthings.email.legacy.mail.FolderType.OUTBOX, app.smallthings.email.legacy.mail.FolderType.TRASH, app.smallthings.email.legacy.mail.FolderType.DRAFTS)) { "Archive folder is not suitable" }
                check(isMoveCapable(reference)) { "Message cannot be archived" }
                if (destination != folderId) {
                    archiveOperations.archiveMessagesSynchronous(accountId, folderId, listOf(message), destination)
                } else return message.databaseId
            }
            LocalMessageAction.TRASH -> {
                val trash = account.trashFolderId ?: error("Trash folder unavailable")
                val trashType = messageStore.getFolder(trash) { it.type } ?: error("Folder unavailable")
                check(trashType !in setOf(app.smallthings.email.legacy.mail.FolderType.OUTBOX,
                    app.smallthings.email.legacy.mail.FolderType.DRAFTS) && trash != account.draftsFolderId) {
                    "Trash folder is not suitable"
                }
                if (requiresRemoteTrashMove(account, folderId, sourceType, sourceLocalOnly, uid)) {
                    check(isMoveCapable(accountId) && isMoveCapable(reference)) { "Message cannot be moved" }
                    requireRemoteTransferFolder(messageStore, folderId)
                    requireRemoteTransferFolder(messageStore, trash)
                    val flavor = if (sourceType != FolderType.SPAM && folderId != account.spamFolderId && account.isMarkMessageAsReadOnDelete) {
                        MoveOrCopyFlavor.MOVE_AND_MARK_AS_READ
                    } else MoveOrCopyFlavor.MOVE
                    moveOrCopyMessageSynchronous(accountId, folderId, listOf(message), trash, flavor)
                } else if (folderId != trash) {
                    check(!localDeleteOperationDecider.isDeleteImmediately(accountId, folderId)) {
                        "Trash would permanently delete this message"
                    }
                    deleteMessagesSynchronous(accountId, folderId, listOf(message), false, account)
                } else return message.databaseId
            }
            LocalMessageAction.PERMANENT_DELETE -> {
                check(account.deletesImmediatelyFrom(folderId)) { "Folder requires a recoverable Trash move" }
                deleteMessagesSynchronous(accountId, folderId, listOf(message), true, account)
                return null
            }
        }
        return destinationIds.getValue(message.databaseId)
    }

    internal fun requiresRemoteTrashMove(
        account: LegacyAccount, folderId: Long, type: FolderType, localOnly: Boolean, uid: String,
    ): Boolean {
        if (folderId == account.trashFolderId) return false
        if (folderId == account.spamFolderId || type == FolderType.SPAM) return true
        return account.deletePolicy == DeletePolicy.ON_DELETE && !localOnly &&
            isMoveCapable(MessageReference(account.id, folderId, uid)) && getBackendOrNull(account.id)?.supportsTrashFolder != true
    }

    private fun requireRemoteTransferFolder(
        store: app.smallthings.email.compat.legacy.mailstore.MessageStore,
        folderId: Long,
    ): FolderType = checkNotNull(store.getFolder(folderId) { folder ->
        check(!folder.isLocalOnly && !folder.serverId.isNullOrEmpty() && folder.type != FolderType.OUTBOX) {
            "Remote folder unavailable"
        }
        folder.type
    }) { "Folder unavailable" }

    @Throws(MessagingException::class)
    fun sendMessageBlocking(accountId: AccountId, message: Message) {
        val backend = getBackend(accountId)
        backend.sendMessage(message)
    }

    /**
     * Attempt to send any messages that are sitting in the Outbox.
     */
    fun sendPendingMessages(
        accountId: AccountId,
        listener: MessagingListener?,
    ) {
        putBackground("sendPendingMessages", listener) {
            if (outboxFolderManager.hasPendingMessagesSync(accountId)) {
                showSendingNotificationIfNecessary(accountId)

                try {
                    sendPendingMessagesSynchronous(accountId)
                } finally {
                    clearSendingNotificationIfNecessary(accountId)
                }
            }
        }
    }

    private fun showSendingNotificationIfNecessary(accountId: AccountId) {
        val account = accountManager.findById(accountId)
        if (account != null && account.isNotifySync) {
            notificationController.showSendingNotification(accountId)
        }
    }

    private fun clearSendingNotificationIfNecessary(accountId: AccountId) {
        val account = accountManager.findById(accountId)
        if (account != null && account.isNotifySync) {
            notificationController.clearSendingNotification(accountId)
        }
    }

    private fun messagesPendingSend(accountId: AccountId): Boolean {
        val outboxFolderId = outboxFolderManager
            .getOutboxFolderIdSync(
                accountId,
                true,
            )
        if (outboxFolderId == -1L) {
            logger.warn(TAG) { "Could not get Outbox folder ID from Account" }
            return false
        }

        val messageStore = messageStoreManager.getMessageStore(accountId)
        return messageStore.getMessageCount(outboxFolderId) > 0
    }

    /**
     * Attempts eligible deliveries and resumes local filing for accepted messages.
     */
    @VisibleForTesting
    fun sendPendingMessagesSynchronous(accountId: AccountId) = sendPendingMessagesSynchronous(accountId, null)

    private fun sendPendingMessagesSynchronous(accountId: AccountId, deferred: List<DeferredOutboxAttempt>?) {
        var lastFailure: Exception? = null
        var completeScan = false
        try {
            val localStore = localStoreProvider.getInstance(accountId)
            val outboxFolderId = outboxFolderManager.getOutboxFolderIdSync(accountId, createIfMissing = deferred == null)
            val localFolder = localStore.getFolder(outboxFolderId)
            if (!localFolder.exists()) return
            localFolder.open()

            // The general message list tolerates partial cursor failures. A send scan must know it was complete.
            val deferredRows = deferred?.filter { it.row.reference.folderId == outboxFolderId }?.associateBy { it.row }
            val rows = deferredRows?.keys?.toList() ?: localStore.outboxStateRepository.getOutboxRows(outboxFolderId)
                .map { (id, uid) -> UiDeleteRow(MessageReference(accountId, outboxFolderId, uid), id, 0L) }
            for (listener in listeners) {
                listener.synchronizeMailboxProgress(accountId, outboxFolderId, 0, rows.size)
            }
            val fetchProfile = FetchProfile().apply {
                add(FetchProfile.Item.ENVELOPE)
                add(FetchProfile.Item.BODY)
            }
            val backend by lazy { getBackend(accountId) }
            var inspectedAllMessages = deferred == null
            for ((index, row) in rows.withIndex()) {
                val owner = accountId to row.databaseId
                val attempt = deferredRows?.get(row)
                if (!reserveForDelivery(row, attempt)) {
                    inspectedAllMessages = false
                    continue
                }
                try {
                    val message = localFolder.getMessage(row.databaseId) ?: continue
                    if (message.uid != row.reference.uid) {
                        inspectedAllMessages = false
                        continue
                    }
                    if (attempt != null && message.isSet(Flag.DELETED)) continue
                    if (attempt?.acceptedAttemptId != null) {
                        val receipt = localStore.outboxStateRepository.getSubmission(row.databaseId)
                        if (receipt?.disposition == OutboxSubmission.Disposition.ACCEPTED && receipt.attemptId == attempt.acceptedAttemptId) {
                            val failure = fileAcceptedMessage(accountId, localStore, message, receipt).asSendFailure()
                            if (failure != null) lastFailure = failure
                        }
                    } else if (message.isSet(Flag.DELETED)) {
                        message.destroy()
                    } else {
                        val failure = sendPendingMessage(accountId, localStore, localFolder, message, fetchProfile) {
                            backend
                        }
                        if (failure != null) lastFailure = failure
                    }
                } finally {
                    releaseOutboxRows(listOf(owner))
                }

                for (listener in listeners) {
                    listener.synchronizeMailboxProgress(accountId, outboxFolderId, index + 1, rows.size)
                }
            }
            completeScan = inspectedAllMessages
        } catch (e: Exception) {
            logger.verbose(TAG, e) { "Failed to scan Outbox" }
        } finally {
            val failure = lastFailure
            if (failure != null) {
                notificationController.showSendFailedNotification(accountId, failure)
            } else if (completeScan) {
                notificationController.clearSendFailedNotification(accountId)
            }
        }
    }

    private fun sendPendingMessage(
        accountId: AccountId,
        localStore: LocalStore,
        localFolder: LocalFolder,
        message: LocalMessage,
        fetchProfile: FetchProfile,
        getBackend: () -> Backend,
    ): Exception? {
        val repository = localStore.outboxStateRepository
        val messageId = message.databaseId
        val submission = repository.getSubmission(messageId)
        if (submission != null) {
            return when (submission.disposition) {
                OutboxSubmission.Disposition.SUBMITTING -> OutboxDeliveryException(OutboxDeliveryStatus.UNCONFIRMED)
                OutboxSubmission.Disposition.ACCEPTED ->
                    fileAcceptedMessage(accountId, localStore, message, submission).asSendFailure()
            }
        }

        try {
            val state = repository.getOutboxState(messageId)
            if (state.sendState == SendState.PAUSED_FOR_DELETE) return null
            if (state.sendState != SendState.READY) {
                val reason = if (state.sendState == SendState.RETRIES_EXCEEDED) "Retries exceeded" else state.sendError
                return MessagingException(reason, true)
            }

            if (message.getHeader(LegacyMail.IDENTITY_HEADER).isNotEmpty() || message.isSet(Flag.DRAFT)) {
                return null
            }

            if (isAuthenticationProblem(accountId, false)) {
                handleAuthenticationFailure(accountId, false)
                return AuthenticationFailedException("Authentication required to send messages")
            }

            localFolder.fetch(listOf(message), fetchProfile, null)
            val backend = getBackend()
            val claim = repository.claimSubmission(messageId, localFolder.databaseId, message.uid) ?: return null
            return submitClaimedMessage(accountId, localStore, localFolder, message, claim, backend)
        } catch (e: Exception) {
            logger.error(TAG, e) { "Failed to prepare an Outbox message" }
            notifySynchronizeMailboxFailed(accountId, localFolder, e)
            return e
        }
    }

    private fun submitClaimedMessage(
        accountId: AccountId,
        localStore: LocalStore,
        localFolder: LocalFolder,
        message: LocalMessage,
        claim: OutboxSubmission,
        backend: Backend,
    ): Exception? {
        val repository = localStore.outboxStateRepository
        val messageId = message.databaseId
        try {
            backend.sendMessage(message)
        } catch (failure: Exception) {
            val requiresAuthentication = failure is AuthenticationFailedException
            val requiresCertificate = failure is CertificateValidationException
            if (failure !is DefiniteSubmissionFailureException && !requiresAuthentication && !requiresCertificate) {
                return OutboxDeliveryException(OutboxDeliveryStatus.UNCONFIRMED)
            }

            try {
                repository.finishRejectedSubmission(
                    messageId = messageId,
                    attemptId = claim.attemptId,
                    permanentFailure = (failure as? MessagingException)?.isPermanentFailure == true,
                    error = failure.message,
                    refundAttempt = requiresAuthentication || requiresCertificate,
                    attemptLimit = LegacyMail.MAX_SEND_ATTEMPTS,
                )
            } catch (e: Exception) {
                logger.warn(TAG, e) { "Could not record Outbox submission rejection" }
                return OutboxDeliveryException(OutboxDeliveryStatus.UNCONFIRMED)
            }

            if (requiresAuthentication) handleAuthenticationFailure(accountId, false)
            if (requiresCertificate) notifyUserIfCertificateProblem(accountId, failure, false)
            handleSendFailure(accountId, localFolder, message, failure)
            return failure
        }

        try {
            repository.markAccepted(messageId, claim.attemptId)
        } catch (e: Exception) {
            logger.warn(TAG, e) { "Could not record Outbox submission acceptance" }
            return OutboxDeliveryException(OutboxDeliveryStatus.UNCONFIRMED)
        }

        return fileAcceptedMessage(
            accountId, localStore, message, claim.copy(disposition = OutboxSubmission.Disposition.ACCEPTED),
        ).asSendFailure()
    }

    private fun fileAcceptedMessage(
        accountId: AccountId,
        localStore: LocalStore,
        message: LocalMessage,
        submission: OutboxSubmission,
    ): OutboxFilingResult {
        val repository = localStore.outboxStateRepository
        val messageId = message.databaseId
        var discardRequested = submission.discardRequested
        try {
            val account = checkNotNull(accountManager.findById(accountId))
            if (discardRequested || !account.hasSentFolder() || !account.isUploadSentMessages) {
                if (!discardRequested) {
                    repository.markDiscardRequested(messageId, submission.attemptId)
                    discardRequested = true
                }
                // Destroy unlinks attachment files. Do not include it in the rollbackable Sent move transaction.
                // A partial cleanup stays permanently accepted and recovery does not fetch or submit its body.
                val folder = message.folder
                val destroyed = folder.destroyOutboxMessageIf(message) {
                    repository.isCurrentMessage(messageId, folder.databaseId, message.uid) &&
                        repository.getSubmission(messageId) == submission.copy(discardRequested = true)
                }
                if (!destroyed) return OutboxFilingResult.UNAVAILABLE
                repository.removeAcceptedSubmission(messageId, submission.attemptId)
            } else {
                val filed = runLocalMessageTransaction(accountId) {
                    if (!repository.isCurrentMessage(messageId, message.folder.databaseId, message.uid) ||
                        repository.getSubmission(messageId) != submission
                    ) return@runLocalMessageTransaction false

                    val sentFolderId = checkNotNull(account.sentFolderId)
                    check(sentFolderId != message.folder.databaseId) { "Sent folder is the Outbox" }
                    val sentFolder = localStore.getFolder(sentFolderId)
                    sentFolder.open()

                    message.setFlag(Flag.X_SEND_IN_PROGRESS, false)
                    message.setFlag(Flag.X_SEND_FAILED, false)
                    message.setFlag(Flag.SEEN, true)

                    val messageStore = messageStoreManager.getMessageStore(accountId)
                    val destinationMessageId = messageStore.moveMessage(messageId, sentFolderId)
                    check(destinationMessageId > 0) { "Could not save a local Sent copy" }
                    if (!sentFolder.isLocalOnly) {
                        val destinationUid = checkNotNull(messageStore.getMessageServerId(destinationMessageId))
                        check(destinationUid.startsWith(localMessageUidPrefixProvider.get()))
                        queuePendingCommand(accountId, PendingAppend.create(sentFolderId, destinationUid))
                        processPendingCommands(accountId)
                    }
                    repository.removeAcceptedSubmission(messageId, submission.attemptId)
                    true
                }
                if (!filed) return OutboxFilingResult.UNAVAILABLE
            }
        } catch (e: Exception) {
            logger.warn(TAG, e) { "Could not finish local filing of an accepted message" }
            return if (discardRequested) OutboxFilingResult.CLEANUP_FAILED else OutboxFilingResult.SAVE_FAILED
        }

        try {
            notifyFolderStatusChanged(accountId, message.folder.databaseId)
        } catch (e: Exception) {
            logger.warn(TAG, e) { "Outbox change listener failed after filing" }
        }
        return if (discardRequested) OutboxFilingResult.CLEANED_UP else OutboxFilingResult.SAVED_TO_SENT
    }

    fun getOutboxDeliveryStatus(reference: MessageReference): OutboxDeliveryStatus? {
        val (accountId, folderId, uid) = reference
        val localStore = localStoreProvider.getInstance(accountId)
        val folder = localStore.getFolder(folderId).apply { open() }
        if (folder.type != FolderType.OUTBOX) return null
        val message = folder.getMessage(uid) ?: return null
        val submission = localStore.outboxStateRepository.getSubmission(message.databaseId)
        if (submission?.disposition == OutboxSubmission.Disposition.ACCEPTED) return submission.deliveryStatus()
        if (synchronized(outboxRowOwners) { (accountId to message.databaseId) in outboxRowOwners }) {
            return OutboxDeliveryStatus.SENDING
        }
        if (submission != null) return submission.deliveryStatus()
        return if (localStore.outboxStateRepository.isPausedForDelete(message.databaseId)) {
            OutboxDeliveryStatus.PAUSED_FOR_DELETE
        } else null
    }

    fun retryAcceptedOutboxFiling(reference: MessageReference, onResult: (OutboxFilingResult) -> Unit) {
        putBackground("retryAcceptedOutboxFiling", null) {
            val result = try {
                retryAcceptedOutboxFilingSynchronous(reference)
            } catch (e: Exception) {
                logger.warn(TAG, e) { "Could not check Outbox filing status" }
                OutboxFilingResult.SAVE_FAILED
            }
            onResult(result)
            result.asSendFailure()?.let { notificationController.showSendFailedNotification(reference.accountId, it) }
        }
    }

    private fun retryAcceptedOutboxFilingSynchronous(reference: MessageReference): OutboxFilingResult {
        val (accountId, folderId, uid) = reference
        val localStore = localStoreProvider.getInstance(accountId)
        val folder = localStore.getFolder(folderId).apply { open() }
        if (folder.type != FolderType.OUTBOX) return OutboxFilingResult.UNAVAILABLE
        val message = folder.getMessage(uid) ?: return OutboxFilingResult.UNAVAILABLE
        val owners = listOf(accountId to message.databaseId)
        if (!reserveOutboxRows(owners)) return OutboxFilingResult.BUSY
        try {
            val current = folder.getMessage(uid) ?: return OutboxFilingResult.UNAVAILABLE
            if (current.databaseId != message.databaseId) return OutboxFilingResult.UNAVAILABLE
            val submission = localStore.outboxStateRepository.getSubmission(current.databaseId)
            if (submission?.disposition != OutboxSubmission.Disposition.ACCEPTED) return OutboxFilingResult.UNAVAILABLE
            return fileAcceptedMessage(accountId, localStore, current, submission)
        } finally {
            releaseOutboxRows(owners)
        }
    }

    private fun OutboxFilingResult.asSendFailure(): OutboxDeliveryException? = when (this) {
        OutboxFilingResult.SAVE_FAILED -> OutboxDeliveryException(OutboxDeliveryStatus.ACCEPTED)
        OutboxFilingResult.CLEANUP_FAILED -> OutboxDeliveryException(OutboxDeliveryStatus.ACCEPTED_DISCARD_PENDING)
        else -> null
    }

    private fun OutboxSubmission.deliveryStatus(): OutboxDeliveryStatus = when {
        disposition == OutboxSubmission.Disposition.SUBMITTING -> OutboxDeliveryStatus.UNCONFIRMED
        discardRequested -> OutboxDeliveryStatus.ACCEPTED_DISCARD_PENDING
        else -> OutboxDeliveryStatus.ACCEPTED
    }

    private fun reserveOutboxRows(owners: List<Pair<AccountId, Long>>): Boolean = synchronized(outboxRowOwners) {
        if (owners.any(outboxRowOwners::contains)) return@synchronized false
        outboxRowOwners.addAll(owners)
        true
    }

    private class DeferredOutboxAttempt(val row: UiDeleteRow, val acceptedAttemptId: String? = null)

    private fun reserveForDelivery(row: UiDeleteRow, deferred: DeferredOutboxAttempt?): Boolean =
        synchronized(outboxRowOwners) {
            if (deferred != null && pendingUiDeleteSends[row] !== deferred) return@synchronized false
            val owner = row.reference.accountId to row.databaseId
            val held = heldUiDeleteSends[owner]
            if (held != null) {
                // A reused row ID can be observed while a stale selection is acquiring its reservations.
                // Resume only the actual folder/UID seen in the delivery scan.
                held.add(row)
                pendingUiDeleteSends.remove(row)
                return@synchronized false
            }
            val reserved = reserveOutboxRows(listOf(owner))
            if (reserved) pendingUiDeleteSends.remove(row)
            reserved
        }

    private fun releaseOutboxRows(owners: List<Pair<AccountId, Long>>) {
        synchronized(outboxRowOwners) { outboxRowOwners.removeAll(owners.toSet()) }
    }

    private fun <T> withOutboxMutation(
        accountId: AccountId,
        messages: List<LocalMessage>,
        action: () -> T,
    ): T {
        val outboxMessages = messages.filter { it.folder?.type == FolderType.OUTBOX }
        val owners = outboxMessages.map { accountId to it.databaseId }
        if (!reserveOutboxRows(owners)) {
            val failure = OutboxDeliveryException(OutboxDeliveryStatus.SENDING)
            if (localTransactionState.get() == null) {
                notificationController.showSendFailedNotification(accountId, failure)
            }
            throw failure
        }
        try {
            if (outboxMessages.isNotEmpty()) {
                val repository = localStoreProvider.getInstance(accountId).outboxStateRepository
                check(outboxMessages.all { repository.isCurrentMessage(it.databaseId, it.folder.databaseId, it.uid) }) {
                    "The Outbox message changed. Open it again to retry."
                }
            }
            return action()
        } finally {
            releaseOutboxRows(owners)
        }
    }

    @Throws(MessagingException::class)
    private fun handleSendFailure(
        accountId: AccountId?, localFolder: LocalFolder, message: Message,
        exception: Exception,
    ) {
        logger.error(TAG, exception) { "Failed to send message" }
        message.setFlag(Flag.X_SEND_FAILED, true)

        notifySynchronizeMailboxFailed(accountId, localFolder, exception)
    }

    private fun notifySynchronizeMailboxFailed(
        accountId: AccountId?, localFolder: LocalFolder,
        exception: Exception,
    ) {
        val folderId = localFolder.databaseId
        val errorMessage = exception.rootCauseMessage
        for (listener in listeners) {
            listener.synchronizeMailboxFailed(accountId, folderId, errorMessage)
        }
    }

    fun isMoveCapable(messageReference: MessageReference): Boolean {
        return !messageReference.uid.startsWith(localMessageUidPrefixProvider.get())
    }

    fun isCopyCapable(message: MessageReference): Boolean {
        return isMoveCapable(message)
    }

    fun isMoveCapable(accountId: AccountId): Boolean {
        val backend = getBackendOrNull(accountId)
        return backend != null && backend.supportsMove
    }

    fun isCopyCapable(accountId: AccountId): Boolean {
        val backend = getBackendOrNull(accountId)
        return backend != null && backend.supportsCopy
    }

    fun isPushCapable(accountId: AccountId): Boolean {
        val backend = getBackendOrNull(accountId)
        return backend != null && backend.isPushCapable
    }

    fun supportsFlags(accountId: AccountId): Boolean {
        return getBackend(accountId).supportsFlags
    }

    fun supportsExpunge(accountId: AccountId): Boolean {
        val backend = getBackendOrNull(accountId)
        return backend != null && backend.supportsExpunge
    }

    fun supportsSearchByDate(accountId: AccountId): Boolean {
        return getBackend(accountId).supportsSearchByDate
    }

    fun supportsUpload(accountId: AccountId): Boolean {
        return getBackend(accountId).supportsUpload
    }

    fun supportsFolderSubscriptions(accountId: AccountId): Boolean {
        return getBackend(accountId).supportsMove
    }

    internal fun queueMove(description: String, accountId: AccountId, messages: List<LocalMessage>, action: () -> Unit) {
        val release = MessageListCache.getCache(accountId).hideForMove(messages)
        try {
            putBackground(description, null) {
                try {
                    action()
                } finally {
                    release()
                }
            }
        } catch (e: IllegalStateException) {
            release()
            throw e
        }
    }

    fun moveMessages(
        srcAccountId: AccountId, srcFolderId: Long,
        messageReferences: List<MessageReference>, destFolderId: Long,
    ) {
        actOnMessageGroup(
            srcAccountId, srcFolderId, messageReferences,
        ) { accountId, _, messages ->
            queueMove("moveMessages", accountId, messages) {
                moveOrCopyMessageSynchronous(
                    accountId,
                    srcFolderId,
                    messages,
                    destFolderId,
                    MoveOrCopyFlavor.MOVE,
                )
            }
        }
    }

    fun moveMessagesInThread(
        srcAccountId: AccountId, srcFolderId: Long,
        messageReferences: List<MessageReference>, destFolderId: Long,
    ) {
        actOnMessageGroup(
            srcAccountId, srcFolderId, messageReferences,
        ) { accountId, _, messages ->
            queueMove("moveMessagesInThread", accountId, messages) {
                try {
                    val messagesInThreads = collectMessagesInThreads(accountId, messages)
                    moveOrCopyMessageSynchronous(
                        accountId, srcFolderId, messagesInThreads, destFolderId,
                        MoveOrCopyFlavor.MOVE,
                    )
                } catch (e: MessagingException) {
                    logger.error(TAG, e) { "Exception while moving messages" }
                }
            }
        }
    }

    fun moveMessage(accountId: AccountId, srcFolderId: Long, message: MessageReference, destFolderId: Long) {
        moveMessages(accountId, srcFolderId, listOf(message), destFolderId)
    }

    fun copyMessages(
        srcAccountId: AccountId,
        srcFolderId: Long,
        messageReferences: List<MessageReference>,
        destFolderId: Long,
    ) {
        actOnMessageGroup(
            srcAccountId, srcFolderId, messageReferences,
        ) { _, _, messages ->
            putBackground("copyMessages", null) {
                moveOrCopyMessageSynchronous(
                    srcAccountId,
                    srcFolderId,
                    messages,
                    destFolderId,
                    MoveOrCopyFlavor.COPY,
                )
            }
        }
    }

    fun copyMessagesInThread(
        srcAccountId: AccountId,
        srcFolderId: Long,
        messageReferences: List<MessageReference>,
        destFolderId: Long,
    ) {
        actOnMessageGroup(
            srcAccountId, srcFolderId, messageReferences,
        ) { accountId, _, messages ->
            putBackground("copyMessagesInThread", null) {
                try {
                    val messagesInThreads = collectMessagesInThreads(accountId, messages)
                    moveOrCopyMessageSynchronous(
                        accountId, srcFolderId, messagesInThreads, destFolderId,
                        MoveOrCopyFlavor.COPY,
                    )
                } catch (e: MessagingException) {
                    logger.error(TAG, e) { "Exception while copying messages" }
                }
            }
        }
    }

    fun copyMessage(accountId: AccountId, srcFolderId: Long, message: MessageReference, destFolderId: Long) {
        copyMessages(accountId, srcFolderId, listOf(message), destFolderId)
    }

    internal fun moveOrCopyMessageSynchronous(
        accountId: AccountId, srcFolderId: Long, inMessages: List<LocalMessage>,
        destFolderId: Long, operation: MoveOrCopyFlavor,
    ) = withOutboxMutation(accountId, inMessages) {
        moveOrCopyReservedMessages(accountId, srcFolderId, inMessages, destFolderId, operation)
    }

    private fun moveOrCopyReservedMessages(
        accountId: AccountId, srcFolderId: Long, inMessages: List<LocalMessage>,
        destFolderId: Long, operation: MoveOrCopyFlavor,
    ): Map<Long, Long> {
        try {
            val localStore = localStoreProvider.getInstance(accountId)
            if (operation == MoveOrCopyFlavor.MOVE && !isMoveCapable(accountId)) {
                return emptyMap()
            }
            if (operation == MoveOrCopyFlavor.COPY && !isCopyCapable(accountId)) {
                return emptyMap()
            }

            val localSrcFolder = localStore.getFolder(srcFolderId)
            localSrcFolder.open()

            val localDestFolder = localStore.getFolder(destFolderId)
            localDestFolder.open()

            var unreadCountAffected = false
            val uids = LinkedList<String>()
            for (message in inMessages) {
                val uid = message.uid
                if (!uid.startsWith(localMessageUidPrefixProvider.get())) {
                    uids.add(uid)
                }

                if (operation == MoveOrCopyFlavor.MOVE_AND_MARK_AS_READ) {
                    if (!message.isSet(Flag.SEEN)) {
                        unreadCountAffected = true
                        message.setFlag(Flag.SEEN, true)
                    }
                } else {
                    if (!unreadCountAffected && !message.isSet(Flag.SEEN)) {
                        unreadCountAffected = true
                    }
                }
            }

            val originals = inMessages.associateBy { it.uid }
            val messages = localSrcFolder.getMessagesByUids(uids).filter { current ->
                val original = originals[current.uid]
                original != null && original.databaseId == current.databaseId && original.uidValidity == current.uidValidity
            }
            return if (messages.isNotEmpty()) {
                moveOrCopyLocalMessages(
                    accountId, srcFolderId, destFolderId, messages, operation, unreadCountAffected, localStore,
                )
            } else {
                processPendingCommands(accountId)
                emptyMap()
            }
        } catch (me: MessagingException) {
            throw IllegalStateException("Error moving message", me)
        }
    }

    @Throws(MessagingException::class)
    private fun moveOrCopyLocalMessages(
        accountId: AccountId, srcFolderId: Long, destFolderId: Long, messages: List<LocalMessage>,
        operation: MoveOrCopyFlavor, unreadCountAffected: Boolean, localStore: LocalStore,
    ): Map<Long, Long> {
        logger.info(TAG) {
            "moveOrCopyMessageSynchronous: source folder = $srcFolderId, ${messages.size} messages, " +
                "destination folder = $destFolderId, operation = ${operation.name}"
        }

        val messageStore = messageStoreManager.getMessageStore(accountId)

        val isCopy = operation == MoveOrCopyFlavor.COPY
        val resultIdMapping = LinkedHashMap<Long, Long>()
        val sourceUids = HashMap<Long, String>()
        var transferredStarredMessage = false
        val transfer = runCatching {
            for (message in messages) {
                val messageId = message.databaseId
                // Use the underlying bulk APIs so the single-message wrapper cannot publish during the transfer.
                // A successful return records the row even if the next SQLite operation fails.
                val transferred = if (isCopy) {
                    messageStore.copyMessages(listOf(messageId), destFolderId)
                } else {
                    messageStore.moveMessages(listOf(messageId), destFolderId)
                }
                resultIdMapping[messageId] = transferred.getValue(messageId)
                sourceUids[messageId] = message.uid
                transferredStarredMessage = transferredStarredMessage || message.isSet(Flag.FLAGGED)
            }

            val destinationUids = messageStore.getMessageServerIds(resultIdMapping.values)
            val uidMap = HashMap<String?, String?>()
            for ((sourceId, destinationId) in resultIdMapping) {
                uidMap[sourceUids[sourceId]] = destinationUids[destinationId]
            }
            queueMoveOrCopy(accountId, srcFolderId, destFolderId, operation, uidMap, messages.originalGeneration())
        }
        val publication = runCatching {
            if (resultIdMapping.isNotEmpty()) {
                val changedFolders = when {
                    !unreadCountAffected && !transferredStarredMessage -> longArrayOf()
                    isCopy -> longArrayOf(destFolderId)
                    else -> longArrayOf(srcFolderId, destFolderId)
                }
                publishLocalTransferChanges(accountId, localStore, changedFolders)
            }
        }

        fun rethrowWithPublication(failure: Throwable): Nothing {
            publication.exceptionOrNull()?.takeUnless { it === failure }?.let(failure::addSuppressed)
            throw failure
        }

        // A write failure stays primary. After a durable enqueue, schedule replay before surfacing observer cancellation.
        transfer.exceptionOrNull()?.let(::rethrowWithPublication)
        runCatching { processPendingCommands(accountId) }.exceptionOrNull()?.let(::rethrowWithPublication)
        publication.getOrThrow()
        return resultIdMapping
    }

    private fun publishLocalTransferChanges(accountId: AccountId, localStore: LocalStore, folderIds: LongArray) {
        val folderListeners = if (folderIds.isEmpty()) emptyList() else listeners.toList()
        LocalMessageTransactionCallbacks.runOrDefer(accountId) {
            var observerSignal: Exception? = null
            var interrupted = false
            fun publish(callback: () -> Unit) {
                try {
                    callback()
                } catch (failure: Exception) {
                    when (failure) {
                        is CancellationException, is InterruptedException -> {
                            val first = observerSignal
                            if (first == null) observerSignal = failure
                            else if (first !== failure) first.addSuppressed(failure)
                            interrupted = interrupted || failure is InterruptedException
                        }
                        else -> logger.warn(TAG) { "Local transfer change callback failed" }
                    }
                }
            }

            try {
                publish(localStore::notifyChange)
                for (listener in folderListeners) {
                    for (folderId in folderIds) {
                        publish { listener.folderStatusChanged(accountId, folderId) }
                    }
                }
            } finally {
                if (interrupted) Thread.currentThread().interrupt()
            }
            observerSignal?.let { throw it }
        }
    }

    fun moveToDraftsFolder(
        accountId: AccountId,
        folderId: Long,
        messages: List<MessageReference>,
        confirmUnconfirmed: Boolean = false,
        onResult: (OutboxDraftMoveResult) -> Unit = {},
    ) {
        require(!confirmUnconfirmed || messages.size == 1) { "Confirm one unconfirmed message at a time" }
        putBackground("moveToDrafts", null) {
            val result = try {
                moveToDraftsFolderInBackground(accountId, folderId, messages, confirmUnconfirmed)
            } catch (e: Exception) {
                logger.error(TAG, e) { "Error moving an Outbox message to Drafts" }
                OutboxDraftMoveResult.FAILED
            }
            onResult(result)
        }
    }

    private fun moveToDraftsFolderInBackground(
        accountId: AccountId, folderId: Long,
        messages: List<MessageReference>,
        confirmUnconfirmed: Boolean,
    ): OutboxDraftMoveResult {
        val localStore = localStoreProvider.getInstance(accountId)
        val folder = localStore.getFolder(folderId).apply { open() }
        if (folder.type != FolderType.OUTBOX || messages.isEmpty()) return OutboxDraftMoveResult.UNAVAILABLE
        if (messages.any { it.accountId != accountId || it.folderId != folderId }) {
            return OutboxDraftMoveResult.UNAVAILABLE
        }
        val queuedMessages = messages.map { reference ->
            folder.getMessage(reference.uid) ?: return OutboxDraftMoveResult.UNAVAILABLE
        }
        val owners = queuedMessages.map { accountId to it.databaseId }
        if (!reserveOutboxRows(owners)) return OutboxDraftMoveResult.BUSY
        try {
            val repository = localStore.outboxStateRepository
            val statuses = queuedMessages.map { message ->
                if (!repository.isCurrentMessage(message.databaseId, folderId, message.uid)) {
                    return OutboxDraftMoveResult.UNAVAILABLE
                }
                repository.getSubmission(message.databaseId)?.deliveryStatus()
            }
            val expectedStatus = if (confirmUnconfirmed) OutboxDeliveryStatus.UNCONFIRMED else null
            if (statuses.any { it != expectedStatus }) return OutboxDraftMoveResult.UNAVAILABLE

            for (queuedMessage in queuedMessages) {
                val message = loadMessage(accountId, folderId, queuedMessage.uid)
                saveDraft(accountId, message, null, message.subject) ?: return OutboxDraftMoveResult.FAILED
                message.destroy()
            }
        } finally {
            releaseOutboxRows(owners)
        }

        try {
            notifyFolderStatusChanged(accountId, folderId)
        } catch (e: Exception) {
            logger.warn(TAG, e) { "Outbox change listener failed after a move to Drafts" }
        }
        return OutboxDraftMoveResult.MOVED
    }

    fun archiveThreads(messages: List<MessageReference>) {
        archiveOperations.archiveThreads(messages)
    }

    fun archiveMessages(messages: List<MessageReference>) {
        archiveOperations.archiveMessages(messages)
    }

    fun archiveMessage(message: MessageReference) {
        archiveOperations.archiveMessage(message)
    }

    fun expunge(accountId: AccountId, folderId: Long) {
        val account = accountManager.findById(accountId) ?: return
        val generation = localGeneration(accountId, folderId)
        putBackground("expunge", null) {
            queueExpunge(accountId, folderId, generation, account)
            processPendingCommands(accountId)
        }
    }

    fun deleteDraftSkippingTrashFolder(accountId: AccountId, messageId: Long) {
        deleteDraft(accountId, messageId, true)
    }

    fun deleteDraft(accountId: AccountId, messageId: Long) {
        deleteDraft(accountId, messageId, false)
    }

    private fun deleteDraft(accountId: AccountId, messageId: Long, skipTrashFolder: Boolean) {
        val account = accountManager.findById(accountId)
        if (account == null) {
            logger.warn(TAG) { "Account not found $accountId" }
            return
        }
        val folderId = account.draftsFolderId
        if (folderId == null) {
            logger.warn(TAG) { "No Drafts folder configured. Can't delete draft." }
            return
        }

        // Server UIDs are unique only within a folder. A drafts-folder change must not retarget a deletion.
        val uid = try {
            localStoreProvider.getInstance(accountId).getFolder(folderId).getMessageUidById(messageId)
        } catch (e: MessagingException) {
            logger.warn(TAG, e) { "Unable to resolve draft in its configured folder" }
            return
        } ?: return
        deleteMessages(listOf(MessageReference(accountId, folderId, uid)), skipTrashFolder)
    }

    fun deleteThreads(messages: List<MessageReference>) {
        actOnMessagesGroupedByAccountAndFolder(
            messages,
        ) { accountId, messageFolder, accountMessages ->
            suppressMessages(accountId, accountMessages)
            putBackground("deleteThreads", null) {
                deleteThreadsSynchronous(
                    accountId,
                    messageFolder.databaseId,
                    accountMessages,
                    false,
                )
            }
        }
    }

    private fun deleteThreadsSynchronous(
        accountId: AccountId, folderId: Long, messages: List<LocalMessage>,
        skipTrashFolder: Boolean,
    ) {
        try {
            val messagesToDelete = collectMessagesInThreads(accountId, messages)
            deleteMessagesSynchronous(accountId, folderId, messagesToDelete, skipTrashFolder)
        } catch (e: MessagingException) {
            logger.error(TAG, e) { "Something went wrong while deleting threads" }
        }
    }

    @Throws(MessagingException::class)
    fun collectMessagesInThreads(accountId: AccountId, messages: List<LocalMessage>): List<LocalMessage> {
        val localStore = localStoreProvider.getInstance(accountId)

        val messagesInThreads = ArrayList<LocalMessage>()
        for (localMessage in messages) {
            val rootId = localMessage.rootId
            val threadId = if (rootId == -1L) localMessage.threadId else rootId

            val messagesInThread = localStore.getMessagesInThread(threadId)

            messagesInThreads.addAll(messagesInThread)
        }

        return messagesInThreads
    }

    /** Only a later commit deletes mail. Ready Outbox entries must stay unsendable even across process death. */
    internal fun prepareUiDeletion(selected: List<UiDeleteRow>, threaded: Boolean): UiMessageDeletion {
        val targets = linkedMapOf<UiDeleteGroup, MutableSet<UiDeleteRow>>()
        val originalMailboxes = mutableMapOf<AccountId, IncomingMailboxScope>()
        for ((accountId, rows) in selected.distinct().groupBy { it.reference.accountId }) {
            val account = accountManager.findById(accountId) ?: error("Account unavailable")
            originalMailboxes[accountId] = IncomingMailboxScope(account)
            val store = localStoreProvider.getInstance(accountId)
            store.database.execute(true) {
                for ((folderId, folderRows) in rows.groupBy { it.reference.folderId }) {
                    val folder = store.getFolder(folderId)
                    val originals = folderRows.map { row ->
                        checkNotNull(folder.getLiveMessage(row.databaseId)?.takeIf {
                            it.uid == row.reference.uid && it.uidValidity == row.uidValidity
                        }) { "Selected message changed" }
                    }
                    val members = if (threaded) collectMessagesInThreads(accountId, originals) else originals
                    for (message in members.filterNot { it.isSet(Flag.DELETED) }) {
                        val ref = message.makeMessageReference()
                        val group = UiDeleteGroup(accountId, ref.folderId, message.folder.type == FolderType.OUTBOX,
                            uiDeletePolicy(account, ref.folderId))
                        targets.getOrPut(group) { linkedSetOf() }.add(UiDeleteRow(ref, message.databaseId, message.uidValidity))
                    }
                }
            }
        }
        check(targets.isNotEmpty()) { "No current messages selected" }
        val outbox = targets.filterKeys { it.outbox }.values.flatten().associateBy { it.reference.accountId to it.databaseId }
        synchronized(outboxRowOwners) {
            check(reserveOutboxRows(outbox.keys.toList())) { "Outbox delivery already active" }
            outbox.keys.forEach { owner -> heldUiDeleteSends[owner] = mutableSetOf() }
        }
        val paused = mutableSetOf<UiDeleteRow>()
        val accepted = mutableMapOf<UiDeleteRow, String>()
        try {
            for ((accountId, rows) in outbox.values.groupBy { it.reference.accountId }) {
                val localStore = localStoreProvider.getInstance(accountId)
                val repository = localStore.outboxStateRepository
                paused += localStore.database.execute(true) {
                    rows.filter { row ->
                        val ref = row.reference
                        check(repository.isCurrentMessage(row.databaseId, ref.folderId, ref.uid)) { "Selected Outbox message changed" }
                        val changed = repository.pauseForDelete(row.databaseId, ref.folderId, ref.uid)
                        if (!changed) {
                            val receipt = repository.getSubmission(row.databaseId)
                            if (receipt?.disposition == OutboxSubmission.Disposition.ACCEPTED) accepted[row] = receipt.attemptId
                        }
                        changed
                    }
                }
            }
        } catch (failure: Throwable) {
            releaseUiDeleteOutbox(outbox)
            throw failure
        }
        val releases = mutableListOf<() -> Unit>()
        return UiMessageDeletion(targets.values.flatten().toSet(), outbox.isNotEmpty(), release = {
            for (release in releases) {
                try {
                    release()
                } catch (e: Exception) {
                    logger.warn(TAG, e) { "Unable to notify message list after releasing staged deletion" }
                }
            }
        }, projection = {
            for ((group, rows) in targets) {
                releases += MessageListCache.getCache(group.accountId).stageDeletion(rows)
            }
        }, releaseDelivery = { restore, done ->
            if (restore && paused.isNotEmpty()) {
                undoOutboxPause(outbox, paused, accepted, done)
            } else {
                releaseUiDeleteOutbox(outbox, accepted = if (restore) accepted else emptyMap())
                done(0)
            }
        }, commit = { selectedRows, done ->
            val selectedTargets = targets.mapValues { (_, rows) -> rows.filter(selectedRows::contains) }
                .filterValues { it.isNotEmpty() }
            putBackground("deleteAfterUndo", null) {
                var failed = 0
                for ((accountId, accountGroups) in selectedTargets.entries.groupBy { it.key.accountId }) {
                    val expected = accountGroups.sumOf { it.value.size }
                    val deleted = try {
                        checkNotNull(accountManager.findById(accountId)) { "Account unavailable" }
                        runLocalMessageTransaction(accountId) {
                            val store = localStoreProvider.getInstance(accountId)
                            accountGroups.sumOf { (group, rows) ->
                                val folder = store.getFolder(group.folderId)
                                val live = rows.mapNotNull { row ->
                                    folder.getLiveMessage(row.databaseId)?.takeIf {
                                        it.uid == row.reference.uid && it.uidValidity == row.uidValidity
                                    }
                                }
                                if (live.isNotEmpty()) {
                                    deleteReservedMessages(accountId, group.folderId, live, false, null, group.policy,
                                        originalMailboxes.getValue(accountId))
                                }
                                live.size
                            }
                        }
                    } catch (e: Exception) {
                        logger.warn(TAG, e) { "Unable to complete staged message deletion" }
                        0
                    }
                    failed += expected - deleted
                }
                done(failed)
            }
        })
    }

    private fun undoOutboxPause(
        outbox: Map<Pair<AccountId, Long>, UiDeleteRow>, paused: Set<UiDeleteRow>, accepted: Map<UiDeleteRow, String>,
        done: (Int) -> Unit,
    ) {
        try {
            putBackground("undoOutboxDelete", null) {
                val restored = mutableSetOf<UiDeleteRow>()
                try {
                    for ((accountId, rows) in paused.groupBy { it.reference.accountId }) {
                        try {
                            if (accountManager.findById(accountId) == null) continue
                            val store = localStoreProvider.getInstance(accountId)
                            restored += store.database.execute(true) {
                                rows.filter { row -> store.outboxStateRepository.undoDeletePause(
                                    row.databaseId, row.reference.folderId, row.reference.uid,
                                ) }
                            }
                        } catch (e: Exception) {
                            logger.warn(TAG, e) { "Could not restore paused Outbox messages" }
                        }
                    }
                } finally {
                    releaseUiDeleteOutbox(outbox, restored, accepted)
                    done(paused.size - restored.size)
                }
            }
        } catch (e: Exception) {
            releaseUiDeleteOutbox(outbox)
            done(paused.size)
        }
    }

    private fun releaseUiDeleteOutbox(
        rows: Map<Pair<AccountId, Long>, UiDeleteRow>, restored: Set<UiDeleteRow> = emptySet(), accepted: Map<UiDeleteRow, String> = emptyMap(),
    ) {
        val missed = synchronized(outboxRowOwners) {
            val attempts = rows.keys.flatMap { owner ->
                heldUiDeleteSends.remove(owner).orEmpty().mapNotNull { row ->
                    // Attempts for an unrelated replacement keep their own intent. A selected
                    // Outbox message can regain its prior delivery intent only on explicit Undo.
                    val selected = rows.getValue(owner)
                    val receipt = accepted[selected].takeIf { row.reference == selected.reference }
                    if (row.reference == selected.reference && selected !in restored && receipt == null) return@mapNotNull null
                    DeferredOutboxAttempt(row, receipt).also { pendingUiDeleteSends[row] = it }
                }
            }
            releaseOutboxRows(rows.keys.toList())
            attempts
        }
        for ((accountId, pending) in missed.groupBy { it.row.reference.accountId }) {
            fun clearPending() = synchronized(outboxRowOwners) {
                pending.forEach { pendingUiDeleteSends.remove(it.row, it) }
            }
            try {
                putBackground("resumeDeferredOutboxRows", null) {
                    try {
                        if (accountManager.findById(accountId) != null) sendPendingMessagesSynchronous(accountId, pending)
                    } finally {
                        clearPending()
                    }
                }
            } catch (failure: Exception) {
                clearPending()
                logger.warn(TAG, failure) { "Could not schedule deferred Outbox delivery" }
            }
        }
    }

    private fun uiDeletePolicy(account: LegacyAccount, folderId: Long,
        immediate: Boolean = localDeleteOperationDecider.isDeleteImmediately(account.id, folderId),
    ) = UiDeletePolicy(
        account.trashFolderId, account.spamFolderId, account.deletePolicy, account.expungePolicy,
        account.isMarkMessageAsReadOnDelete, immediate,
    )

    fun deleteMessage(message: MessageReference) {
        deleteMessages(listOf(message), false)
    }

    fun deleteMessages(messages: List<MessageReference>) {
        deleteMessages(messages, false)
    }

    private fun deleteMessages(messages: List<MessageReference>, skipTrashFolder: Boolean) {
        actOnMessagesGroupedByAccountAndFolder(
            messages,
        ) { accountId, messageFolder, accountMessages ->
            suppressMessages(accountId, accountMessages)
            putBackground("deleteMessages", null) {
                deleteMessagesSynchronous(
                    accountId,
                    messageFolder.databaseId,
                    accountMessages,
                    skipTrashFolder,
                )
            }
        }
    }

    private fun deleteMessagesSynchronous(
        accountId: AccountId, folderId: Long, messages: List<LocalMessage>,
        skipTrashFolder: Boolean, explicitFolderAction: LegacyAccount? = null,
    ) = withOutboxMutation(accountId, messages) {
        deleteReservedMessages(accountId, folderId, messages, skipTrashFolder, explicitFolderAction)
    }

    private fun deleteReservedMessages(
        accountId: AccountId, folderId: Long, messages: List<LocalMessage>,
        skipTrashFolder: Boolean, explicitFolderAction: LegacyAccount?, stagedPolicy: UiDeletePolicy? = null,
        originalMailbox: IncomingMailboxScope? = null,
    ): Map<Long, Long> {
        try {
            val localOnlyMessages = ArrayList<LocalMessage>()
            val syncedMessages = ArrayList<LocalMessage>()
            val syncedMessageUids = ArrayList<String>()
            for (message in messages) {
                val reference = message.makeMessageReference()
                LocalMessageTransactionCallbacks.runOrDefer(accountId) {
                    notificationController.removeNewMailNotification(accountId, reference)
                }

                val uid = message.uid
                if (uid.startsWith(localMessageUidPrefixProvider.get())) {
                    localOnlyMessages.add(message)
                } else {
                    syncedMessages.add(message)
                    syncedMessageUids.add(uid)
                }
            }

            val backend = getBackend(accountId)

            val localStore = localStoreProvider.getInstance(accountId)
            val localFolder = localStore.getFolder(folderId)
            localFolder.open()

            var destinationIds = emptyMap<Long, Long>()
            var uidMap: HashMap<String?, String?>? = null
            val account = accountManager.findById(accountId)
            if (account == null) {
                check(explicitFolderAction == null && stagedPolicy == null) { "Account unavailable" }
                logger.warn(TAG) { "Account not found $accountId" }
                return emptyMap()
            }
            check(originalMailbox == null || originalMailbox.matches(account)) { "Mailbox changed" }
            val trashFolderId = account.trashFolderId
            val doNotMoveToTrashFolder = skipTrashFolder ||
                localDeleteOperationDecider.isDeleteImmediately(accountId, folderId)

            if (stagedPolicy != null) {
                check(uiDeletePolicy(account, folderId, doNotMoveToTrashFolder) == stagedPolicy) {
                    "Delete policy changed"
                }
            }
            explicitFolderAction?.let { expected ->
                check(account.trashFolderId == expected.trashFolderId && account.spamFolderId == expected.spamFolderId &&
                    account.deletePolicy == expected.deletePolicy && account.expungePolicy == expected.expungePolicy) { "Delete policy changed" }
                if (skipTrashFolder) {
                    check(account.deletesImmediatelyFrom(folderId)) { "Folder requires a recoverable Trash move" }
                } else {
                    check(!doNotMoveToTrashFolder) { "Trash would permanently delete this message" }
                    check(localFolder.isLocalOnly || syncedMessageUids.isEmpty() ||
                        account.deletePolicy != DeletePolicy.ON_DELETE || backend.supportsTrashFolder) { "Remote Trash move unavailable" }
                }
            }

            var localTrashFolder: LocalFolder? = null
            if (doNotMoveToTrashFolder) {
                logger.debug(TAG) { "Not moving deleted messages to local Trash folder. Removing local copies." }

                if (localOnlyMessages.isNotEmpty()) {
                    localFolder.destroyMessages(localOnlyMessages)
                }
                if (syncedMessages.isNotEmpty()) {
                    localFolder.setFlags(syncedMessages, setOf(Flag.DELETED), true)
                }
            } else {
                logger.debug(TAG) { "Deleting messages in normal folder, moving" }
                localTrashFolder = localStore.getFolder(trashFolderId!!)

                val moved = moveMessagesToTrash(accountId, account, messages, trashFolderId)
                destinationIds = moved.destinationIds
                uidMap = moved.uidMap
            }

            if (localTrashFolder != null) {
                notifyFolderStatusChanged(accountId, folderId, trashFolderId!!)
            } else {
                notifyFolderStatusChanged(accountId, folderId)
            }

            logger.debug(TAG) { "Delete policy for account $accountId is ${account.deletePolicy}" }

            queueRemoteDelete(
                accountId, account, backend, localFolder, trashFolderId, syncedMessageUids, uidMap,
                doNotMoveToTrashFolder, syncedMessages.originalGeneration(),
            )

            unsuppressMessages(accountId, messages)
            return destinationIds
        } catch (me: MessagingException) {
            throw IllegalStateException("Error deleting message from local store.", me)
        }
    }

    private data class TrashMove(val destinationIds: Map<Long, Long>, val uidMap: HashMap<String?, String?>)

    @Throws(MessagingException::class)
    private fun moveMessagesToTrash(
        accountId: AccountId, account: LegacyAccount, messages: List<LocalMessage>, trashFolderId: Long,
    ): TrashMove {
        val messageStore = messageStoreManager.getMessageStore(accountId)

        val messageIds = ArrayList<Long>()
        val messageIdToUidMapping = HashMap<Long, String>()
        for (message in messages) {
            val messageId = message.databaseId
            messageIds.add(messageId)
            messageIdToUidMapping[messageId] = message.uid
        }

        val moveMessageIdMapping: Map<Long, Long> =
            messageStore.moveMessages(messageIds, trashFolderId)

        val destinationMapping: Map<Long, String> =
            messageStore.getMessageServerIds(moveMessageIdMapping.values)
        val uidMap = HashMap<String?, String?>()
        for ((sourceMessageId, destinationMessageId) in moveMessageIdMapping) {
            val sourceUid = messageIdToUidMapping[sourceMessageId]
            val destinationUid = destinationMapping[destinationMessageId]
            uidMap[sourceUid] = destinationUid
        }

        if (account.isMarkMessageAsReadOnDelete) {
            val destinationMessageIds = moveMessageIdMapping.values
            messageStore.setFlag(destinationMessageIds, Flag.SEEN, true)
        }

        return TrashMove(moveMessageIdMapping, uidMap)
    }

    @Throws(MessagingException::class)
    private fun queueRemoteDelete(
        accountId: AccountId, account: LegacyAccount, backend: Backend, localFolder: LocalFolder,
        trashFolderId: Long?, syncedMessageUids: List<String>, uidMap: HashMap<String?, String?>?,
        doNotMoveToTrashFolder: Boolean, generation: Long?,
    ) {
        val folderId = localFolder.databaseId
        val outboxFolderId = if (localTransactionState.get() != null) {
            // The manager's cold-cache sync wrapper dispatches to another thread.
            // Keep this lookup on the transaction owner to avoid waiting on our own SQLite lock.
            check(localTransactionState.get()!!.accountId == accountId)
            OutboxFolderStorage.getOrCreate(localStoreProvider.getInstance(accountId), true)
        } else {
            outboxFolderManager.getOutboxFolderIdSync(accountId, true)
        }

        if (folderId == outboxFolderId && outboxFolderId != -1L) {
            if (doNotMoveToTrashFolder || !supportsUpload(accountId)) return
            for (destinationUid in checkNotNull(uidMap).values) {
                // If the message was in the Outbox, then it has been copied to local Trash, and has
                // to be copied to remote trash
                val command = PendingAppend.create(trashFolderId!!, destinationUid)
                queuePendingCommand(accountId, command)
            }
            processPendingCommands(accountId)
        } else if (localFolder.isLocalOnly) {
            // Nothing to do on the remote side
        } else if (syncedMessageUids.isNotEmpty()) {
            if (account.deletePolicy == DeletePolicy.ON_DELETE) {
                if (doNotMoveToTrashFolder || !backend.supportsTrashFolder) {
                    queueDelete(accountId, folderId, syncedMessageUids, generation, account)
                } else {
                    val syncedUids = syncedMessageUids.toHashSet()
                    val remoteUidMap = checkNotNull(uidMap).filterKeys { it in syncedUids }
                    val operation = if (account.isMarkMessageAsReadOnDelete) {
                        MoveOrCopyFlavor.MOVE_AND_MARK_AS_READ
                    } else {
                        MoveOrCopyFlavor.MOVE
                    }
                    queueMoveOrCopy(accountId, folderId, trashFolderId!!, operation, remoteUidMap, generation, account)
                }
                processPendingCommands(accountId)
            } else if (account.deletePolicy == DeletePolicy.MARK_AS_READ) {
                queueSetFlag(accountId, localFolder.databaseId, true, Flag.SEEN, syncedMessageUids, generation, account)
                processPendingCommands(accountId)
            } else {
                logger.debug(TAG) { "Delete policy ${account.deletePolicy} prevents delete from server" }
            }
        }
    }

    fun processPendingEmptySpam(
        accountId: AccountId,
        folderId: Long,
        folderServerId: String?,
        mailboxScope: IncomingMailboxScope?,
    ) {
        processPendingEmptyFolder(accountId, folderId, folderServerId, mailboxScope, spam = true)
    }

    fun processPendingEmptyTrash(
        accountId: AccountId,
        folderId: Long,
        folderServerId: String?,
        mailboxScope: IncomingMailboxScope?,
    ) {
        processPendingEmptyFolder(accountId, folderId, folderServerId, mailboxScope, spam = false)
    }

    private fun processPendingEmptyFolder(
        accountId: AccountId,
        folderId: Long,
        folderServerId: String?,
        mailboxScope: IncomingMailboxScope?,
        spam: Boolean,
    ) {
        // Old targetless commands retire without a side effect. Preserve an unrecognized target in queue order.
        if (IncomingMailboxScope.isUnreadableEmptyTarget(folderId, folderServerId, mailboxScope)) {
            throw MessagingException("Queued empty-folder action retained: unrecognized mailbox scope")
        }
        val (account, folder) = resolveEmptyFolder(accountId, folderId, folderServerId, mailboxScope, spam) ?: return
        if (folder.isLocalOnly || !backendManager.deleteAllMessages(account, folder.serverId)) return
        val (_, currentFolder) = resolveEmptyFolder(accountId, folderId, folderServerId, mailboxScope, spam) ?: return
        currentFolder.destroyDeletedMessages()
        compact(accountId)
    }

    private fun resolveEmptyFolder(
        accountId: AccountId,
        folderId: Long,
        folderServerId: String?,
        mailboxScope: IncomingMailboxScope?,
        spam: Boolean,
    ): Pair<LegacyAccount, LocalFolder>? {
        // Older queued commands had no target. Never infer one from a later account setting.
        if (folderId <= 0 || folderServerId.isNullOrEmpty()) return null
        val account = accountManager.findById(accountId) ?: return null
        if (!account.isFinishedSetup || mailboxScope?.matches(account) != true) return null
        val configuredId = if (spam) account.spamFolderId else account.trashFolderId
        if (configuredId != folderId) return null

        val folder = localStoreProvider.getInstance(accountId).getFolder(folderId)
        if (!folder.exists()) return null
        folder.open()
        return if (folder.serverId == folderServerId) account to folder else null
    }

    fun emptySpam(
        accountId: AccountId,
        folderId: Long,
        folderServerId: String,
        mailboxScope: IncomingMailboxScope,
        listener: MessagingListener?,
    ) {
        emptyFolder(accountId, folderId, folderServerId, mailboxScope, spam = true, listener)
    }

    fun emptyTrash(
        accountId: AccountId,
        folderId: Long,
        folderServerId: String,
        mailboxScope: IncomingMailboxScope,
        listener: MessagingListener?,
    ) {
        emptyFolder(accountId, folderId, folderServerId, mailboxScope, spam = false, listener)
    }

    private fun emptyFolder(
        accountId: AccountId,
        folderId: Long,
        folderServerId: String,
        mailboxScope: IncomingMailboxScope,
        spam: Boolean,
        listener: MessagingListener?,
    ) {
        putBackground(if (spam) "emptySpam" else "emptyTrash", listener) {
            try {
                val (account, folder) = resolveEmptyFolder(accountId, folderId, folderServerId, mailboxScope, spam) ?: return@putBackground
                val localOnly = folder.isLocalOnly || (!spam && account.incomingServerSettings.type == Protocols.POP3)
                if (!localOnly && !backendManager.supportsScopedFolderDeletion(account)) return@putBackground
                if (localOnly) {
                    folder.clearAllMessages()
                } else {
                    folder.destroyLocalOnlyMessages()
                    folder.setFlags(setOf(Flag.DELETED), true)
                }

                notifyFolderStatusChanged(accountId, folderId)
                if (!localOnly) {
                    val command = if (spam) PendingEmptySpam.create(folderId, folderServerId, mailboxScope)
                        else PendingEmptyTrash.create(folderId, folderServerId, mailboxScope)
                    queuePendingCommand(accountId, command)
                    processPendingCommands(accountId)
                }
            } catch (e: Exception) {
                logger.error(TAG, e) { "Empty folder failed" }
            }
        }
    }

    fun clearFolder(accountId: AccountId, folderId: Long) {
        putBackground("clearFolder", null) { clearFolderSynchronous(accountId, folderId) }
    }

    @VisibleForTesting
    fun clearFolderSynchronous(accountId: AccountId, folderId: Long) {
        try {
            val localFolder = localStoreProvider.getInstance(accountId).getFolder(folderId)
            localFolder.open()
            // Clearing a cache must never discard live Outbox submissions.
            if (localFolder.type == FolderType.OUTBOX) return
            localFolder.clearAllMessages()
        } catch (e: Exception) {
            logger.error(TAG, e) { "clearFolder failed" }
        }
    }

    /**
     * Find out whether the account type only supports a local Trash folder.
     *
     * Note: Currently this is only the case for POP3 accounts.
     *
     * @param accountId The AccountId to check.
     * @return `true` if the account only has a local Trash folder that is not synchronized with a folder on the
     * server. `false` otherwise.
     */
    fun performPeriodicMailSync(accountId: AccountId): Boolean {
        val latch = CountDownLatch(1)
        val syncError = MutableBoolean(false)
        checkMail(
            accountId, false, false, true,
            object : SimpleMessagingListener() {
                override fun checkMailFinished(context: Context?, accountId: AccountId?) {
                    latch.countDown()
                }

                override fun synchronizeMailboxFailed(accountId: AccountId?, folderId: Long, message: String?) {
                    syncError.value = true
                }
            },
        )

        logger.verbose(TAG) { "performPeriodicMailSync($accountId) about to await latch release" }

        try {
            latch.await()
            logger.verbose(TAG) { "performPeriodicMailSync($accountId) got latch release" }
        } catch (e: Exception) {
            logger.error(TAG, e) { "Interrupted while awaiting latch release" }
        }

        val success = !syncError.value
        if (success) {
            val now = System.currentTimeMillis()
            val updatedAccount = accountManager.updateSync(
                accountId,
            ) { account: LegacyAccount -> account.updateLastSyncTime(now) }
            if (updatedAccount == null) {
                logger.warn(TAG) { "Account not found $accountId" }
            } else {
                logger.verbose(TAG) { "Account $accountId successfully synced @ ${Date(now)}" }
            }
        }

        return success
    }

    /**
     * Checks mail for one or multiple accounts. If account is null all accounts are checked.
     */
    override fun checkMail(
        accountId: AccountId?, ignoreLastCheckedTime: Boolean, useManualWakeLock: Boolean,
        notify: Boolean,
        listener: MessagingListener?,
    ) {
        val wakeLock: WakeLock?
        if (useManualWakeLock) {
            val pm = DI.get(PowerManager::class.java)

            wakeLock = pm.newWakeLock("LegacyMail MessagingController.checkMail")
            wakeLock.setReferenceCounted(false)
            wakeLock.acquire(LegacyMail.MANUAL_WAKE_LOCK_TIMEOUT.toLong())
        } else {
            wakeLock = null
        }

        for (l in getListeners(listener)) {
            l.checkMailStarted(context, accountId)
        }
        putBackground("checkMail", listener) {
            try {
                logger.info(TAG) { "Starting mail check" }

                val accountIds: MutableList<AccountId>
                if (accountId != null) {
                    accountIds = ArrayList(1)
                    accountIds.add(accountId)
                } else {
                    val accounts = accountManager.findAll()
                    accountIds = ArrayList(accounts.size)
                    for ((id) in accountManager.findAll()) {
                        accountIds.add(id)
                    }
                }

                for (synAccountId in accountIds) {
                    checkMailForAccount(synAccountId, ignoreLastCheckedTime, notify, listener)
                }
            } catch (e: Exception) {
                logger.error(TAG, e) { "Unable to synchronize mail" }
            }
            putBackground("finalize sync", null) {
                logger.info(TAG) { "Finished mail sync" }

                wakeLock?.release()
                for (l in getListeners(listener)) {
                    l.checkMailFinished(context, accountId)
                }
            }
        }
    }

    private fun checkMailForAccount(
        accountId: AccountId, ignoreLastCheckedTime: Boolean, notify: Boolean,
        listener: MessagingListener?,
    ) {
        logger.info(TAG) { "Synchronizing account $accountId" }

        val notificationState = NotificationState()

        sendPendingMessages(accountId, listener)

        refreshFolderListIfStale(accountId)

        try {
            val localStore = localStoreProvider.getInstance(accountId)
            for (folder in localStore.getPersonalNamespaces(false)) {
                folder.open()

                // Never sync a folder that isn't displayed or not enabled for sync
                if (!folder.enabledForAccountSync) {
                    continue
                }

                synchronizeFolder(accountId, folder, ignoreLastCheckedTime, notify, listener, notificationState)
            }
        } catch (e: MessagingException) {
            logger.error(TAG, e) { "Unable to synchronize account $accountId" }
        } finally {
            putBackground("clear notification flag for $accountId", null) {
                logger.verbose(TAG) { "Clearing notification flag for $accountId" }

                clearFetchingMailNotification(accountId)
            }
        }
    }

    private fun synchronizeFolder(
        accountId: AccountId, folder: LocalFolder, ignoreLastCheckedTime: Boolean,
        notify: Boolean, listener: MessagingListener?, notificationState: NotificationState,
    ) {
        putBackground("sync${folder.serverId}", null) {
            synchronizeFolderInBackground(
                accountId,
                folder,
                ignoreLastCheckedTime,
                notify,
                listener,
                notificationState,
            )
        }
    }

    private fun synchronizeFolderInBackground(
        accountId: AccountId, folder: LocalFolder,
        ignoreLastCheckedTime: Boolean,
        notify: Boolean, listener: MessagingListener?, notificationState: NotificationState,
    ) {
        logger.verbose(TAG) { "Folder ${folder.serverId} was last synced @ ${Date(folder.lastChecked)}" }

        if (!ignoreLastCheckedTime) {
            val lastCheckedTime = folder.lastChecked
            val now = System.currentTimeMillis()

            if (lastCheckedTime > now) {
                // The time this folder was last checked lies in the future. We better ignore this and sync now.
            } else {
                val account = accountManager.findById(accountId) ?: return
                val syncInterval = account.automaticCheckIntervalMinutes * 60L * 1000L
                val nextSyncTime = lastCheckedTime + syncInterval
                if (nextSyncTime > now) {
                    logger.verbose(TAG) {
                        "Not syncing folder ${folder.serverId}, previously synced @ ${Date(lastCheckedTime)} which " +
                            "would be too recent for the account sync interval"
                    }
                    return
                }
            }
        }

        try {
            showFetchingMailNotificationIfNecessary(accountId, folder)
            try {
                synchronizeMailboxSynchronous(accountId, folder.databaseId, notify, listener, notificationState)
            } finally {
                showEmptyFetchingMailNotificationIfNecessary(accountId)
            }
        } catch (e: Exception) {
            logger.error(TAG, e) { "Exception while processing folder $accountId:${folder.serverId}" }
        }
    }

    private fun showFetchingMailNotificationIfNecessary(accountId: AccountId, folder: LocalFolder) {
        val account = accountManager.findById(accountId) ?: return
        if (account.isNotifySync) {
            notificationController.showFetchingMailNotification(accountId, folder)
        }
    }

    private fun showEmptyFetchingMailNotificationIfNecessary(accountId: AccountId) {
        val account = accountManager.findById(accountId) ?: return
        if (account.isNotifySync) {
            notificationController.showEmptyFetchingMailNotification(accountId)
        }
    }

    private fun clearFetchingMailNotification(accountId: AccountId) {
        notificationController.clearFetchingMailNotification(accountId)
    }

    fun compact(accountId: AccountId) {
        putBackground("compact: $accountId", null) {
            try {
                val messageStore = messageStoreManager.getMessageStore(accountId)
                messageStore.compact()
            } catch (e: Exception) {
                logger.error(TAG, e) { "Failed to compact account $accountId" }
            }
        }
    }

    fun deleteAccount(accountId: AccountId) {
        notificationController.clearNewMailNotifications(accountId, false)
        memorizingMessagingListener.removeAccount(accountId)
    }

    /**
     * Save a draft message.
     */
    fun saveDraft(accountId: AccountId, message: Message, existingDraftId: Long?, plaintextSubject: String?): Long? {
        return draftOperations.saveDraft(accountId, message, existingDraftId, plaintextSubject)
    }

    fun getId(message: Message?): Long? {
        if (message is LocalMessage) {
            return message.databaseId
        } else {
            logger.warn(TAG) { "MessagingController.getId() called without a LocalMessage" }
            return null
        }
    }

    init {
        this.outboxFolderManager = outboxFolderManager
        this.accountManager = accountManager

        controllerThread = Thread { runInBackground() }
        controllerThread.name = "MessagingController"
        controllerThread.start()
        addListener(memorizingMessagingListener)

        initializeControllerExtensions(controllerExtensions)

        draftOperations = DraftOperations(
            this, messageStoreManager, saveMessageDataCreator, localMessageUidPrefixProvider,
            accountManager,
        )
        notificationOperations =
            NotificationOperations(notificationController, accountManager, outboxFolderManager)
        archiveOperations = ArchiveOperations(this, accountManager, featureFlagProvider)
    }

    private class Command : Comparable<Command> {
        var runnable: Runnable? = null
        var listener: MessagingListener? = null
        var description: String? = null
        var isForegroundPriority: Boolean = false

        var sequence: Int = sequencing.getAndIncrement()

        override fun compareTo(other: Command): Int {
            return if (other.isForegroundPriority && !isForegroundPriority) {
                1
            } else if (!other.isForegroundPriority && isForegroundPriority) {
                -1
            } else {
                (sequence - other.sequence)
            }
        }
    }

    fun clearNotifications(search: LocalMessageSearch) {
        put("clearNotifications", null) {
            notificationOperations.clearNotifications(search)
        }
    }

    fun cancelNotificationsForAccount(accountId: AccountId) {
        notificationController.clearNewMailNotifications(accountId, true)
    }

    fun cancelNotificationForMessage(accountId: AccountId, messageReference: MessageReference) {
        notificationController.removeNewMailNotification(accountId, messageReference)
    }

    @Deprecated("")
    fun clearCertificateErrorNotifications(accountId: AccountId, incoming: Boolean) {
        notificationController.clearCertificateErrorNotifications(accountId, incoming)
    }

    fun notifyUserIfCertificateProblem(accountId: AccountId, exception: Exception?, incoming: Boolean) {
        if (exception is CertificateValidationException) {
            notificationController.showCertificateErrorNotification(accountId, incoming)
        }
    }

    fun checkAuthenticationProblem(accountId: AccountId) {
        // checking incoming server configuration
        if (isAuthenticationProblem(accountId, true)) {
            handleAuthenticationFailure(accountId, true)
            return
        } else {
            clearAuthenticationErrorNotification(accountId, true, true)
        }

        // checking outgoing server configuration
        if (isAuthenticationProblem(accountId, false)) {
            handleAuthenticationFailure(accountId, false)
        } else {
            clearAuthenticationErrorNotification(accountId, false, true)
        }
    }

    private fun isAuthenticationProblem(accountId: AccountId, incoming: Boolean): Boolean {
        val account = accountManager.findById(accountId) ?: return false

        val serverSettings = getServerSettings(account, incoming)

        return serverSettings.isMissingCredentials ||
            serverSettings.authenticationType == AuthType.XOAUTH2 && account.oAuthState == null
    }

    private fun getServerSettings(accountId: AccountId, incoming: Boolean): ServerSettings? {
        return accountManager.findById(accountId)?.let { account -> getServerSettings(account, incoming) }
    }

    private fun getServerSettings(account: LegacyAccount, incoming: Boolean): ServerSettings {
        return if (incoming) account.incomingServerSettings else account.outgoingServerSettings
    }

    private fun clearAuthenticationErrorNotification(
        accountId: AccountId, incoming: Boolean, clearOnlyForOAuthAccounts: Boolean,
    ) {
        if (featureFlagProvider.provide(GeneratedFeatureFlagKey.DISPLAY_IN_APP_NOTIFICATIONS).isEnabled()) {
            val serverSettings = getServerSettings(accountId, incoming) ?: return
            if (clearOnlyForOAuthAccounts && serverSettings.authenticationType != AuthType.XOAUTH2) {
                return
            }

            // Account removal can race both lookups while sync completion is being delivered.
            val notification = createAuthenticationErrorNotification(accountId, incoming) ?: return
            notificationManager.dismiss(notification)
                .onEach { outcome -> logger.verbose(TAG) { "notificationDismisser outcome = $outcome" } }
                .launchIn(notificationScope)
        }
    }

    internal fun actOnMessagesGroupedByAccountAndFolder(messages: List<MessageReference>, actor: MessageActor) {
        val accountMap = groupMessagesByAccountAndFolder(messages)

        for ((accountId, folderMap) in accountMap)
            for ((folderId, messageList) in folderMap) {
                actOnMessageGroup(accountId, folderId, messageList, actor)
            }
    }

    private fun groupMessagesByAccountAndFolder(
        messages: List<MessageReference>,
    ): Map<AccountId, Map<Long, List<MessageReference>>> {
        return messages
            .groupBy { it.accountId }
            .mapValues { (_, accountMessages) -> accountMessages.groupBy { it.folderId } }
    }

    private fun actOnMessageGroup(
        accountId: AccountId, folderId: Long, messageReferences: List<MessageReference>, actor: MessageActor,
    ) {
        try {
            val messageFolder = localStoreProvider.getInstance(accountId).getFolder(folderId)
            val localMessages = messageFolder.getMessagesByReference(messageReferences)
            actor.act(accountId, messageFolder, localMessages)
        } catch (e: MessagingException) {
            logger.error(TAG, e) { "Error loading account?!" }
        }
    }

    internal fun interface MessageActor {
        fun act(accountId: AccountId, messageFolder: LocalFolder, messages: List<LocalMessage>)
    }

    @Suppress("TooManyFunctions")
    internal inner class ControllerSyncListener(
        private val accountId: AccountId,
        private val listener: MessagingListener?,
        private val suppressNotifications: Boolean,
        private val notificationState: NotificationState,
    ) : SyncListener {
        private val localStore = getLocalStoreOrThrow(accountId)
        var syncFailed: Boolean = false

        override fun syncStarted(folderServerId: String) {
            val folderId = getFolderId(accountId, folderServerId)
            for (messagingListener in getListeners(listener)) {
                messagingListener.synchronizeMailboxStarted(accountId, folderId)
            }
        }

        override fun syncAuthenticationSuccess() {
            clearAuthenticationErrorNotification(accountId, true, false)
            notificationController.clearAuthenticationErrorNotification(accountId, true)
        }

        override fun syncHeadersStarted(folderServerId: String) {
            for (messagingListener in getListeners(listener)) {
                messagingListener.synchronizeMailboxHeadersStarted(accountId, folderServerId)
            }
        }

        override fun syncHeadersProgress(folderServerId: String, completed: Int, total: Int) {
            for (messagingListener in getListeners(listener)) {
                messagingListener.synchronizeMailboxHeadersProgress(accountId, folderServerId, completed, total)
            }
        }

        override fun syncHeadersFinished(
            folderServerId: String, totalMessagesInMailbox: Int,
            numNewMessages: Int,
        ) {
            for (messagingListener in getListeners(listener)) {
                messagingListener.synchronizeMailboxHeadersFinished(
                    accountId, folderServerId, totalMessagesInMailbox,
                    numNewMessages,
                )
            }
        }

        override fun syncProgress(folderServerId: String, completed: Int, total: Int) {
            val folderId = getFolderId(accountId, folderServerId)
            for (messagingListener in getListeners(listener)) {
                messagingListener.synchronizeMailboxProgress(accountId, folderId, completed, total)
            }
        }

        override fun syncNewMessage(
            folderServerId: String, messageServerId: String,
            isOldMessage: Boolean,
        ) {
            // Send a notification of this message

            val message = loadMessage(folderServerId, messageServerId)
            val localFolder = message.folder
            if (!suppressNotifications &&
                notificationStrategy.shouldNotifyForMessage(accountId, localFolder, message, isOldMessage)
            ) {
                // Notify with the localMessage so that we don't have to recalculate the content preview.
                val silent = notificationState.wasNotified
                notificationController.addNewMailNotification(accountId, message, silent)
                notificationState.wasNotified = true
            }

            if (!message.isSet(Flag.SEEN)) {
                for (messagingListener in getListeners(listener)) {
                    messagingListener.synchronizeMailboxNewMessage(accountId, folderServerId, message)
                }
            }
        }

        override fun syncRemovedMessage(folderServerId: String, messageServerId: String) {
            for (messagingListener in getListeners(listener)) {
                messagingListener.synchronizeMailboxRemovedMessage(accountId, folderServerId, messageServerId)
            }

            val folderId = getFolderId(accountId, folderServerId)
            val messageReference = MessageReference(accountId, folderId, messageServerId)
            notificationController.removeNewMailNotification(accountId, messageReference)
        }

        override fun syncFlagChanged(folderServerId: String, messageServerId: String) {
            var shouldBeNotifiedOf = false
            val message = loadMessage(folderServerId, messageServerId)
            if (message.isSet(Flag.DELETED) || isMessageSuppressed(message)) {
                syncRemovedMessage(folderServerId, message.uid)
            } else {
                val localFolder = message.folder
                if (notificationStrategy.shouldNotifyForMessage(accountId, localFolder, message, false)) {
                    shouldBeNotifiedOf = true
                }
            }

            // we're only interested in messages that need removing
            if (!shouldBeNotifiedOf) {
                val messageReference = message.makeMessageReference()
                notificationController.removeNewMailNotification(accountId, messageReference)
            }
        }

        override fun syncFinished(folderServerId: String) {
            val folderId = getFolderId(accountId, folderServerId)
            for (messagingListener in getListeners(listener)) {
                messagingListener.synchronizeMailboxFinished(accountId, folderId)
            }
        }

        override fun syncFailed(folderServerId: String, message: String, exception: Exception?) {
            syncFailed = true

            if (exception is AuthenticationFailedException) {
                handleAuthenticationFailure(accountId, true)
            } else {
                notifyUserIfCertificateProblem(accountId, exception, true)
            }

            val folderId = getFolderId(accountId, folderServerId)
            for (messagingListener in getListeners(listener)) {
                messagingListener.synchronizeMailboxFailed(accountId, folderId, message)
            }
        }

        override fun folderStatusChanged(folderServerId: String) {
            val folderId = getFolderId(accountId, folderServerId)
            for (messagingListener in getListeners(listener)) {
                messagingListener.folderStatusChanged(accountId, folderId)
            }
        }

        private fun loadMessage(folderServerId: String?, messageServerId: String?): LocalMessage {
            try {
                val localFolder = localStore.getFolder(folderServerId)
                localFolder.open()
                return localFolder.getMessage(messageServerId)
            } catch (e: MessagingException) {
                throw IllegalStateException("Could not load message ($folderServerId:$messageServerId)", e)
            }
        }
    }

    internal enum class MoveOrCopyFlavor {
        MOVE, COPY, MOVE_AND_MARK_AS_READ
    }

    companion object {
        val SYNC_FLAGS: Set<Flag> = EnumSet.of(Flag.SEEN, Flag.FLAGGED, Flag.ANSWERED, Flag.FORWARDED)

        private const val FOLDER_LIST_STALENESS_THRESHOLD = 30 * 60 * 1000L

        private const val TAG = "MessagingController"
        private const val STOP_TIMEOUT_MILLIS = 1000L
        private const val PUT_COMMAND_RETRY_DELAY_MILLIS = 200L

        @JvmStatic
        fun getInstance(): MessagingController {
            return DI.get(MessagingController::class.java)
        }

        private fun getUidsFromMessages(messages: List<LocalMessage>): List<String> {
            val uids = ArrayList<String>(messages.size)
            for (i in messages.indices) {
                uids.add(messages[i].uid)
            }
            return uids
        }

        private val sequencing = AtomicInteger(0)

        // The UI, work scheduling, and Binder service run in the app process. A replacement controller
        // in that process shares these owners until the old controller has actually finished its attempt.
        private val outboxRowOwners = mutableSetOf<Pair<AccountId, Long>>()
        // A deferred pass belongs to the exact row that an existing send pass tried to claim.
        private val heldUiDeleteSends = mutableMapOf<Pair<AccountId, Long>, MutableSet<UiDeleteRow>>()
        private val pendingUiDeleteSends = mutableMapOf<UiDeleteRow, DeferredOutboxAttempt>()
    }
}
