package app.smallthings.email.legacy.backend.imap

import app.smallthings.email.backend.MailBackend
import app.smallthings.email.backend.Receive
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.legacy.backend.api.BackendPusher
import app.smallthings.email.legacy.backend.api.BackendPusherCallback
import app.smallthings.email.legacy.backend.api.BackendStorage
import app.smallthings.email.legacy.backend.api.IMAP_UID_VALIDITY
import app.smallthings.email.legacy.backend.api.SearchPage
import app.smallthings.email.legacy.logging.Log
import app.smallthings.email.legacy.mail.AuthenticationFailedException
import app.smallthings.email.legacy.mail.FetchProfile
import app.smallthings.email.legacy.mail.FetchProfile.Item.BODY
import app.smallthings.email.legacy.mail.FetchProfile.Item.ENVELOPE
import app.smallthings.email.legacy.mail.FetchProfile.Item.FLAGS
import app.smallthings.email.legacy.mail.FetchProfile.Item.STRUCTURE
import app.smallthings.email.legacy.mail.MessageDownloadState
import app.smallthings.email.legacy.mail.fetchedBodyFiles
import app.smallthings.email.legacy.mail.helper.fetchProfileOf
import app.smallthings.email.legacy.mail.power.PowerManager
import app.smallthings.email.legacy.mail.store.imap.IdleRefreshManager
import app.smallthings.email.legacy.mail.store.imap.IdleRefreshTimeoutProvider
import app.smallthings.email.legacy.mail.store.imap.IdleRefreshTimer
import app.smallthings.email.legacy.mail.store.imap.ImapFolder
import app.smallthings.email.legacy.mail.store.imap.ImapMessage
import app.smallthings.email.legacy.mail.store.imap.ImapStore
import app.smallthings.email.legacy.mail.store.imap.SectionReceiptListener
import java.io.IOException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

internal class CommandDownloadMessage(private val backendStorage: BackendStorage, private val imapStore: ImapStore) {

    suspend fun downloadSearchPage(page: SearchPage) {
        if (page.isEmpty()) return
        page.checkCurrent()
        imapStore.selected(page.serverId, Selected.DOWNLOAD) {
            val folder = this
            val local = backendStorage.getFolder(page.serverId)
            val headers = fetchProfileOf(FLAGS, ENVELOPE)
            val structure = fetchProfileOf(STRUCTURE)
            var offset = 0
            while (offset < page.size) {
                currentCoroutineContext().ensureActive()
                page.checkCurrent()
                val count = MailBackend.searchWindow(
                    page.size - offset, page.epoch, folder.getUidValidity(), local.getFolderExtraNumber(IMAP_UID_VALIDITY),
                )
                val ids = page.subList(offset, offset + count).distinct()
                val messages = ids.map { uid ->
                    if (MailBackend.fetchStep(Receive.SEARCH_UID, 0, head = uid) != 1) {
                        throw MessagingException("Invalid search UID")
                    }
                    folder.getMessage(uid)
                }
                // RealImapFolder requires separate header and structure fetches.
                val envelopes = this@CommandDownloadMessage.fetch(folder, messages, headers)
                currentCoroutineContext().ensureActive()
                page.checkCurrent()
                val parts = this@CommandDownloadMessage.fetch(folder, messages, structure)
                currentCoroutineContext().ensureActive()
                page.checkCurrent()
                val ready = MailBackend.searchWindow(
                    ids.size, page.epoch, folder.getUidValidity(), local.getFolderExtraNumber(IMAP_UID_VALIDITY),
                    envelopes, parts,
                )
                if (ready > 0) local.insertSearchResults(page.withIds(ids.subList(0, ready)), messages.subList(0, ready))
                if (ready != ids.size) throw MessagingException("Requested message was unavailable")
                offset += count
            }
        }
    }

    suspend fun downloadCompleteMessage(folderServerId: String, messageServerId: String, expectedUidValidity: Long? = null, publish: ((app.smallthings.email.legacy.mail.Message) -> Unit)? = null) {
        imapStore.selected(folderServerId, Selected.DOWNLOAD) {
            val message = getMessage(messageServerId)
            val ownedFiles = if (publish != null) message.fetchedBodyFiles() else null
            ownedFiles.use {
                if (expectedUidValidity != null && getUidValidity() != expectedUidValidity) {
                    throw MessagingException("Mailbox identity changed")
                }
                val receipt = this@CommandDownloadMessage.fetch(this, listOf(message), fetchProfileOf(FLAGS, BODY))
                when (MailBackend.fetchStep(Receive.CACHE, receipt, if (publish != null) 1 else 0)) {
                    1 -> backendStorage.getFolder(folderServerId).saveMessage(message, MessageDownloadState.FULL)
                    2 -> checkNotNull(publish).invoke(message)
                    else -> throw MessagingException("Requested message was unavailable")
                }
            }
        }
    }

    private suspend fun fetch(folder: ImapFolder, rows: List<ImapMessage>, profile: FetchProfile): Int {
        var received = 0
        folder.fetch(rows, profile, object : SectionReceiptListener {
            override suspend fun onFetchResponse(message: ImapMessage, isFirstResponse: Boolean) {
                val index = rows.indexOfFirst { it === message }
                if (index >= 0) received = received or (1 shl index)
            }
        }, maxDownloadSize = 0)
        return received
    }
}

/**
 * Manages [ImapFolderPusher] instances that listen for changes to individual folders.
 */
internal class ImapBackendPusher(
    private val imapStore: ImapStore,
    private val powerManager: PowerManager,
    private val idleRefreshManager: IdleRefreshManager,
    private val pushConfigProvider: ImapPushConfigProvider,
    private val callback: BackendPusherCallback,
    private val accountName: String,
    backgroundDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val folderPusherFactory: ((String, ImapPusherCallback) -> ImapFolderPusher)? = null,
) : BackendPusher {
    private val coroutineScope = CoroutineScope(backgroundDispatcher)
    private val lock = Any()
    private var stopped = false
    private var started = false
    private var resetting = false
    private val pushFolders = mutableMapOf<String, ImapFolderPusher>()
    private var currentFolderServerIds: Set<String> = emptySet()
    private val pushFolderSleeping = mutableMapOf<String, IdleRefreshTimer>()

    private val idleRefreshTimeoutProvider = object : IdleRefreshTimeoutProvider {
        override val idleRefreshTimeoutMs
            get() = currentIdleRefreshMs
    }

    @Volatile
    private var currentMaxPushFolders = 0

    @Volatile
    private var currentIdleRefreshMs = 15 * 60 * 1000L

    override fun start() {
        synchronized(lock) {
            if (started || stopped) return
            started = true
        }
        coroutineScope.launch {
            pushConfigProvider.maxPushFoldersFlow.collect { maxPushFolders ->
                currentMaxPushFolders = maxPushFolders
                reconcileFolders()
            }
        }

        coroutineScope.launch {
            pushConfigProvider.idleRefreshMinutesFlow.collect { idleRefreshMinutes ->
                val millis = idleRefreshMinutes * 60_000L
                if (currentIdleRefreshMs != millis) {
                    currentIdleRefreshMs = millis
                    val workers = synchronized(lock) { pushFolders.values.toList() }
                    for (worker in workers) worker.refresh()
                }
            }
        }
    }

    override fun updateFolders(folderServerIds: Collection<String>) = reconcileFolders(folderServerIds.toSet())

    private fun reconcileFolders(snapshot: Set<String>? = null) {
        val stop = ArrayList<ImapFolderPusher>()
        val start = ArrayList<ImapFolderPusher>()
        synchronized(lock) {
            if (stopped) return
            if (snapshot != null) currentFolderServerIds = snapshot
            if (resetting) return

            val ids = LinkedHashSet(currentFolderServerIds)
            ids.addAll(pushFolders.keys)
            ids.addAll(pushFolderSleeping.keys)
            if (ids.isEmpty()) return
            val rows = ByteArray(ids.size)
            ids.forEachIndexed { i, id ->
                val wanted = if (i < currentFolderServerIds.size) 1 else 0
                val worker = if (id in pushFolders) 2 else 0
                val retry = pushFolderSleeping[id]?.let { if (it.isWaiting) 4 else 8 } ?: 0
                rows[i] = (wanted or worker or retry).toByte()
            }
            if (!MailBackend.folderPush(rows, currentMaxPushFolders)) return
            ids.forEachIndexed { i, id ->
                when (rows[i].toInt()) {
                    0 -> Unit
                    1 -> {
                        pushFolderSleeping.remove(id)
                        val worker = createImapFolderPusher(id)
                        pushFolders[id] = worker
                        start.add(worker)
                    }
                    2 -> {
                        pushFolderSleeping.remove(id)?.retireTimer()
                        pushFolders.remove(id)?.let(stop::add)
                    }
                    else -> error("Unexpected IMAP push transition")
                }
            }
        }
        for (worker in stop) worker.stop()
        for (worker in start) worker.start()
    }

    private fun IdleRefreshTimer.retireTimer() {
        try {
            cancel()
        } catch (e: RuntimeException) {
            if (e is java.util.concurrent.CancellationException) throw e
            Log.w("ImapBackendPusher", "Could not clear retired timer")
        }
    }

    override fun stop() = retire(permanent = true)
    override fun reconnect() = retire(permanent = false)

    private fun retire(permanent: Boolean) {
        val workers: List<ImapFolderPusher>
        val timers: List<IdleRefreshTimer>
        synchronized(lock) {
            if (stopped || (resetting && !permanent)) return
            resetting = true
            if (permanent) {
                stopped = true
                currentFolderServerIds = emptySet()
            }
            workers = pushFolders.values.toList()
            timers = pushFolderSleeping.values.toList()
            pushFolders.clear()
            pushFolderSleeping.clear()
        }
        if (permanent) coroutineScope.cancel()
        try {
            for (worker in workers) worker.stop()
            for (timer in timers) timer.retireTimer()
            if (!permanent) imapStore.closeAllConnections()
        } finally {
            synchronized(lock) { resetting = false }
        }
        if (!permanent) reconcileFolders()
    }

    private fun createImapFolderPusher(folderServerId: String): ImapFolderPusher {
        lateinit var owner: ImapFolderPusher
        val folderCallback = object : ImapPusherCallback {
            override fun onPushEvent(folderServerId: String, lifetime: Job) {
                if (!isCurrentWorker(folderServerId, owner)) return
                callback.onPushEvent(folderServerId, lifetime)
                if (isCurrentWorker(folderServerId, owner)) idleRefreshManager.resetTimers()
            }

            override fun onPushError(folderServerId: String, exception: Exception) {
                handlePushError(folderServerId, owner, exception)
            }

            override fun onPushNotSupported() {
                coroutineScope.launch {
                    if (isCurrentWorker(folderServerId, owner)) callback.onPushNotSupported()
                }
            }
        }
        owner = folderPusherFactory?.invoke(folderServerId, folderCallback) ?: ImapFolderPusher(
            imapStore = imapStore,
            powerManager = powerManager,
            idleRefreshManager = idleRefreshManager,
            callback = folderCallback,
            accountName = accountName,
            folderServerId = folderServerId,
            idleRefreshTimeoutProvider = idleRefreshTimeoutProvider,
        )
        return owner
    }

    private fun isCurrentWorker(folderServerId: String, worker: ImapFolderPusher): Boolean =
        synchronized(lock) { !stopped && pushFolders[folderServerId] === worker }

    private fun handlePushError(folderServerId: String, worker: ImapFolderPusher, exception: Exception) {
        synchronized(lock) {
            if (stopped || pushFolders[folderServerId] !== worker) return
            pushFolders.remove(folderServerId)
            val reason = when (exception) {
                is AuthenticationFailedException -> 0
                is IOException -> 1
                is MessagingException -> if (exception.isPermanentFailure) 3 else 2
                else -> 3
            }
            val timeout = MailBackend.pushRetry(reason)
            try {
                pushFolderSleeping[folderServerId] = idleRefreshManager.startTimer(timeout) { reconcileFolders() }
            } catch (e: RuntimeException) {
                if (e is java.util.concurrent.CancellationException) throw e
                // Alarm permission can disappear during IDLE. Do not spin or invent a wakeup.
                callback.onPushError(e)
                return
            }
            if (pushFolders.isEmpty()) callback.onPushError(exception)
        }
    }
}
