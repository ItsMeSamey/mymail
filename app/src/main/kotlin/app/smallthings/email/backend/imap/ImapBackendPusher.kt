package app.smallthings.email.legacy.backend.imap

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

private const val TAG = "ImapBackendPusher"

private const val IO_ERROR_TIMEOUT = 5 * 60 * 1000L
private const val UNEXPECTED_ERROR_TIMEOUT = 60 * 60 * 1000L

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
    private val pushFolders = mutableMapOf<String, ImapFolderPusher>()
    private var currentFolderServerIds: Collection<String> = emptySet()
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
        coroutineScope.launch {
            pushConfigProvider.maxPushFoldersFlow.collect { maxPushFolders ->
                currentMaxPushFolders = maxPushFolders
                updateFolders()
            }
        }

        coroutineScope.launch {
            pushConfigProvider.idleRefreshMinutesFlow.collect { idleRefreshMinutes ->
                currentIdleRefreshMs = idleRefreshMinutes * 60 * 1000L
                refreshFolderTimers()
            }
        }
    }

    private fun refreshFolderTimers() {
        synchronized(lock) {
            for (pushFolder in pushFolders.values) {
                pushFolder.refresh()
            }
        }
    }

    override fun updateFolders(folderServerIds: Collection<String>) {
        reconcileFolders(folderServerIds.toList())
    }

    private fun updateFolders() = reconcileFolders()

    private fun reconcileFolders(newFolderServerIds: Collection<String>? = null) {
        val stopFolderPushers: List<ImapFolderPusher>
        val startFolderPushers: List<ImapFolderPusher>
        synchronized(lock) {
            if (stopped) return
            if (newFolderServerIds != null) currentFolderServerIds = newFolderServerIds

            val maxPushFolders = currentMaxPushFolders
            val pushFolderServerIds = if (currentFolderServerIds.size > maxPushFolders) {
                currentFolderServerIds.take(maxPushFolders)
            } else {
                currentFolderServerIds
            }

            val oldRunningFolderServerIds = pushFolders.keys
            val oldFolderServerIds = oldRunningFolderServerIds + pushFolderSleeping.keys
            val removeFolderServerIds = oldFolderServerIds - pushFolderServerIds
            stopFolderPushers = removeFolderServerIds
                .asSequence()
                .onEach { folderServerId -> cancelRetryTimer(folderServerId) }
                .map { folderServerId -> pushFolders.remove(folderServerId) }
                .filterNotNull()
                .toList()

            val startFolderServerIds = pushFolderServerIds - oldRunningFolderServerIds
            startFolderPushers = startFolderServerIds
                .asSequence()
                .filterNot { folderServerId -> isWaitingForRetry(folderServerId) }
                .onEach { folderServerId -> pushFolderSleeping.remove(folderServerId) }
                .map { folderServerId ->
                    createImapFolderPusher(folderServerId).also { folderPusher ->
                        pushFolders[folderServerId] = folderPusher
                    }
                }
                .toList()
        }

        for (folderPusher in stopFolderPushers) {
            folderPusher.stop()
        }

        for (folderPusher in startFolderPushers) {
            folderPusher.start()
        }
    }

    override fun stop() {
        Log.v(TAG, "ImapBackendPusher.stop()")

        synchronized(lock) {
            if (stopped) return
            stopped = true
        }

        coroutineScope.cancel()

        synchronized(lock) {
            for (pushFolder in pushFolders.values) {
                pushFolder.stop()
            }
            pushFolders.clear()

            for (retryTimer in pushFolderSleeping.values) {
                retryTimer.cancel()
            }
            pushFolderSleeping.clear()

            currentFolderServerIds = emptySet()
        }
    }

    override fun reconnect() {
        Log.v(TAG, "ImapBackendPusher.reconnect()")

        synchronized(lock) {
            if (stopped) return
            for (pushFolder in pushFolders.values) {
                pushFolder.stop()
            }
            pushFolders.clear()

            for (retryTimer in pushFolderSleeping.values) {
                retryTimer.cancel()
            }
            pushFolderSleeping.clear()
        }

        imapStore.closeAllConnections()

        updateFolders()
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

            when (exception) {
                is AuthenticationFailedException -> {
                    Log.v(TAG, "Authentication failure when attempting to use IDLE")
                    // TODO: This could be happening because of too many connections to the host. Ideally we'd want to
                    //  detect this case and use a lower timeout.

                    startRetryTimer(folderServerId, UNEXPECTED_ERROR_TIMEOUT)
                }
                is IOException -> {
                    Log.v(TAG, "I/O error while trying to use IDLE")

                    startRetryTimer(folderServerId, IO_ERROR_TIMEOUT)
                }
                is MessagingException -> {
                    Log.v(TAG, "MessagingException")

                    if (exception.isPermanentFailure) {
                        startRetryTimer(folderServerId, UNEXPECTED_ERROR_TIMEOUT)
                    } else {
                        startRetryTimer(folderServerId, IO_ERROR_TIMEOUT)
                    }
                }
                else -> {
                    Log.v(TAG, "Unexpected error")
                    startRetryTimer(folderServerId, UNEXPECTED_ERROR_TIMEOUT)
                }
            }

            if (pushFolders.isEmpty()) {
                callback.onPushError(exception)
            }
        }
    }

    private fun startRetryTimer(folderServerId: String, timeout: Long) {
        Log.v(TAG, "ImapBackendPusher for folder %s sleeping for %d ms", folderServerId, timeout)
        pushFolderSleeping[folderServerId] = idleRefreshManager.startTimer(timeout, ::restartFolderPushers)
    }

    private fun cancelRetryTimer(folderServerId: String) {
        Log.v(TAG, "Canceling ImapBackendPusher retry timer for folder %s", folderServerId)
        pushFolderSleeping.remove(folderServerId)?.cancel()
    }

    private fun isWaitingForRetry(folderServerId: String): Boolean {
        return pushFolderSleeping[folderServerId]?.isWaiting == true
    }

    private fun restartFolderPushers() {
        Log.v(TAG, "Refreshing ImapBackendPusher (at least one retry timer has expired)")

        updateFolders()
    }
}
