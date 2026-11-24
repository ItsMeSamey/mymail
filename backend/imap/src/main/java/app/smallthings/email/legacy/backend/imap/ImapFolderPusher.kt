package app.smallthings.email.legacy.backend.imap

import app.smallthings.email.legacy.mail.power.PowerManager
import app.smallthings.email.legacy.mail.store.imap.IdleRefreshManager
import app.smallthings.email.legacy.mail.store.imap.IdleRefreshTimeoutProvider
import app.smallthings.email.legacy.mail.store.imap.IdleResult
import app.smallthings.email.legacy.mail.store.imap.ImapFolderIdler
import app.smallthings.email.legacy.mail.store.imap.ImapStore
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

    @Volatile
    private var stopPushing = false

    fun start() {
        if (stopPushing) return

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

        stopPushing = true
        folderIdler?.stop()
    }

    internal fun runPushLoop() {
        if (stopPushing) return

        val wakeLock = powerManager.newWakeLock("ImapFolderPusher")
        wakeLock.acquire()
        try {
            if (stopPushing) return
            callback.onPushEvent(folderServerId)
            if (stopPushing) return

            val idler = ImapFolderIdler.create(
                idleRefreshManager,
                wakeLock,
                imapStore,
                folderServerId,
                idleRefreshTimeoutProvider,
            )
            folderIdler = idler

            while (!stopPushing) {
                val result = idler.idle()
                if (stopPushing) break
                when (result) {
                    IdleResult.SYNC -> callback.onPushEvent(folderServerId)
                    IdleResult.STOPPED -> stopPushing = true
                    IdleResult.NOT_SUPPORTED -> {
                        stopPushing = true
                        callback.onPushNotSupported()
                    }
                }
            }
        } catch (e: Exception) {
            if (!stopPushing) {
                Log.v(TAG, "IMAP push worker failed")
                callback.onPushError(folderServerId, e)
            }
        } finally {
            folderIdler = null
            wakeLock.release()
        }
    }
}
