package app.smallthings.email.legacy.backend.imap

import app.smallthings.email.backend.MailBackend
import app.smallthings.email.legacy.backend.api.BackendPusher
import app.smallthings.email.legacy.backend.api.BackendPusherCallback
import app.smallthings.email.legacy.mail.AuthenticationFailedException
import app.smallthings.email.legacy.mail.power.PowerManager
import app.smallthings.email.legacy.mail.store.imap.IdleRefreshManager
import app.smallthings.email.legacy.mail.store.imap.IdleRefreshTimeoutProvider
import app.smallthings.email.legacy.mail.store.imap.IdleRefreshTimer
import app.smallthings.email.legacy.mail.store.imap.ImapStore
import java.io.IOException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.legacy.logging.Log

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
