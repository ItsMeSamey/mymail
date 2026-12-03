package app.smallthings.email.legacy.backend.imap

import app.smallthings.email.legacy.mail.power.PowerManager
import app.smallthings.email.legacy.mail.store.imap.IdleRefreshManager
import app.smallthings.email.legacy.mail.store.imap.IdleRefreshTimeoutProvider
import app.smallthings.email.legacy.mail.store.imap.IdleResult
import app.smallthings.email.legacy.mail.store.imap.ImapFolderIdler
import app.smallthings.email.legacy.mail.store.imap.ImapStore
import kotlinx.coroutines.Job
import kotlin.concurrent.thread
import app.smallthings.email.legacy.logging.Log

private const val TAG = "ImapFolderPusher"

/**
 * Listens for changes to an IMAP folder in a dedicated thread.
 */
class ImapFolderPusher(
    private val imapStore: ImapStore,
    private val powerManager: PowerManager,
    private val idleRefreshManager: IdleRefreshManager,
    private val callback: ImapPusherCallback,
    private val accountName: String,
    private val folderServerId: String,
    private val idleRefreshTimeoutProvider: IdleRefreshTimeoutProvider,
) {
    @Volatile
    private var folderIdler: ImapFolderIdler? = null

    private val lifetime = Job()

    fun start() {
        if (!lifetime.isActive) return

        Log.v(TAG, "Starting ImapFolderPusher for %s / %s", accountName, folderServerId)

        thread(name = "ImapFolderPusher-$accountName-$folderServerId") {
            Log.v(TAG, "Starting ImapFolderPusher thread for %s / %s", accountName, folderServerId)

            runPushLoop()

            Log.v(TAG, "Exiting ImapFolderPusher thread for %s / %s", accountName, folderServerId)
        }
    }

    fun refresh() {
        Log.v(TAG, "Refreshing ImapFolderPusher for %s / %s", accountName, folderServerId)

        folderIdler?.refresh()
    }

    fun stop() {
        Log.v(TAG, "Stopping ImapFolderPusher for %s / %s", accountName, folderServerId)

        lifetime.cancel()
        folderIdler?.stop()
    }

    internal fun runPushLoop() {
        if (!lifetime.isActive) return

        val wakeLock = powerManager.newWakeLock("ImapFolderPusher")
        wakeLock.acquire()
        try {
            if (!lifetime.isActive) return
            callback.onPushEvent(folderServerId, lifetime)
            if (!lifetime.isActive) return

            val idler = ImapFolderIdler.create(
                idleRefreshManager,
                wakeLock,
                imapStore,
                folderServerId,
                idleRefreshTimeoutProvider,
            )
            folderIdler = idler

            while (lifetime.isActive) {
                val result = idler.idle()
                if (!lifetime.isActive) break
                when (result) {
                    IdleResult.SYNC -> callback.onPushEvent(folderServerId, lifetime)
                    IdleResult.STOPPED -> lifetime.cancel()
                    IdleResult.NOT_SUPPORTED -> {
                        lifetime.cancel()
                        callback.onPushNotSupported()
                    }
                }
            }
        } catch (e: Exception) {
            if (lifetime.isActive) {
                Log.v(TAG, "IMAP push worker failed")
                callback.onPushError(folderServerId, e)
            }
        } finally {
            folderIdler = null
            wakeLock.release()
        }
    }
}
