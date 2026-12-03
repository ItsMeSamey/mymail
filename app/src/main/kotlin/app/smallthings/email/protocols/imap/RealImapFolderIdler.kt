package app.smallthings.email.legacy.mail.store.imap

import app.smallthings.email.legacy.mail.power.WakeLock
import java.io.IOException
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.legacy.logging.Log

private const val TAG = "RealImapFolderIdler"

private const val SOCKET_EXTRA_TIMEOUT_MS = 2 * 60 * 1000L

internal class RealImapFolderIdler(
    private val idleRefreshManager: IdleRefreshManager,
    private val wakeLock: WakeLock,
    private val imapStore: ImapStore,
    private val connectionProvider: ImapConnectionProvider,
    private val folderServerId: String,
    private val idleRefreshTimeoutProvider: IdleRefreshTimeoutProvider,
) : ImapFolderIdler {
    private val logTag = "ImapFolderIdler[$folderServerId]"

    private var folder: ImapFolder? = null

    @get:Synchronized
    @set:Synchronized
    private var idleRefreshTimer: IdleRefreshTimer? = null

    @Volatile
    private var stopRequested = false

    private var continuationReceived = false
    private var doneSent = false

    override fun idle(): IdleResult {
        Log.v(TAG, "%s.idle()", logTag)

        if (stopRequested) return IdleResult.STOPPED
        val folder = imapStore.getFolder(folderServerId)
        folder.open(OpenMode.READ_ONLY)
        synchronized(this) { this.folder = folder }

        try {
            if (stopRequested) return IdleResult.STOPPED
            return folder.idle().also { idleResult ->
                Log.v(TAG, "%s.idle(): result=%s", logTag, idleResult)
            }
        } finally {
            synchronized(this) {
                continuationReceived = false
                this.folder = null
            }
            folder.close()
        }
    }

    @Synchronized
    override fun refresh() {
        Log.v(TAG, "%s.refresh()", logTag)
        endIdle()
    }

    @Synchronized
    override fun stop() {
        Log.v(TAG, "%s.stop()", logTag)
        stopRequested = true
        endIdle()
    }

    private fun endIdle() {
        if (continuationReceived && !doneSent) {
            idleRefreshTimer?.cancel()

            try {
                sendDone()
            } catch (e: IOException) {
                Log.v(TAG, e, "%s: IOException while sending DONE", logTag)
            }
        }
    }

    private fun ImapFolder.idle(): IdleResult {
        var result = IdleResult.STOPPED

        val connection = connectionProvider.getConnection(this)!!
        if (!connection.isIdleCapable) {
            Log.w(TAG, "%s: IDLE not supported by server", logTag)
            return IdleResult.NOT_SUPPORTED
        }

        var stopIdle = false
        do {
            synchronized(this@RealImapFolderIdler) {
                if (stopRequested) return IdleResult.STOPPED
                continuationReceived = false
                doneSent = false
            }

            connection.setSocketDefaultReadTimeout()

            val tag = connection.sendCommand("IDLE", false)

            var receivedRelevantResponse = false
            do {
                val response = connection.readResponse()
                if (response.tag == tag) {
                    Log.w(TAG, "%s.idle(): IDLE command completed without a continuation request response", logTag)
                    return IdleResult.NOT_SUPPORTED
                } else if (response.isRelevant) {
                    receivedRelevantResponse = true
                }
            } while (!response.isContinuationRequested)

            synchronized(this@RealImapFolderIdler) {
                continuationReceived = true
                if (receivedRelevantResponse && !stopRequested) {
                    Log.v(TAG, "%s.idle(): Received a relevant untagged response right after sending IDLE command", logTag)
                    result = IdleResult.SYNC
                    stopIdle = true
                }
                if (stopRequested || stopIdle) sendDone() else connection.setSocketIdleReadTimeout()
            }

            var response: ImapResponse
            do {
                idleRefreshTimer = idleRefreshManager.startTimer(
                    timeout = idleRefreshTimeoutProvider.idleRefreshTimeoutMs,
                    callback = ::idleRefresh,
                )

                wakeLock.release()

                try {
                    response = connection.readResponse()
                } finally {
                    wakeLock.acquire()
                    idleRefreshTimer?.cancel()
                }

                if (response.isRelevant && !stopIdle && !stopRequested) {
                    Log.v(TAG, "%s.idle(): Received a relevant untagged response during IDLE", logTag)
                    result = IdleResult.SYNC
                    stopIdle = true
                    sendDone()
                } else if (!response.isTagged) {
                    Log.v(TAG, "%s.idle(): Ignoring untagged response", logTag)
                }
            } while (response.tag != tag)

            if (!response.isOk) {
                throw MessagingException("Received non-OK response to IDLE command")
            }
            synchronized(this@RealImapFolderIdler) { continuationReceived = false }
        } while (!stopIdle && !stopRequested)

        connection.setSocketDefaultReadTimeout()

        return if (stopRequested) IdleResult.STOPPED else result
    }

    @Synchronized
    private fun idleRefresh() {
        Log.v(TAG, "%s.idleRefresh()", logTag)

        if (!continuationReceived || doneSent) {
            Log.v(TAG, "%s: Connection is not in a state where it can be refreshed.", logTag)
            return
        }

        try {
            sendDone()
        } catch (e: IOException) {
            Log.v(TAG, e, "%s: IOException while sending DONE", logTag)
        }
    }

    @Synchronized
    private fun sendDone() {
        if (!continuationReceived || doneSent) return
        val folder = folder ?: return
        val connection = connectionProvider.getConnection(folder) ?: return

        synchronized(connection) {
            if (connection.isConnected) {
                doneSent = true
                connection.setSocketDefaultReadTimeout()
                try {
                    connection.sendContinuation("DONE")
                } catch (e: IOException) {
                    Log.v(TAG, e, "%s: IOException while sending DONE", logTag)
                    throw e
                }
            }
        }
    }

    private fun ImapConnection.setSocketIdleReadTimeout() {
        setSocketReadTimeout((idleRefreshTimeoutProvider.idleRefreshTimeoutMs + SOCKET_EXTRA_TIMEOUT_MS).toInt())
    }

    private val ImapResponse.isRelevant: Boolean
        get() {
            return if (!isTagged && size >= 2) {
                ImapResponseParser.equalsIgnoreCase(get(1), "EXISTS") ||
                    ImapResponseParser.equalsIgnoreCase(get(1), "EXPUNGE") ||
                    ImapResponseParser.equalsIgnoreCase(get(1), "FETCH")
            } else {
                false
            }
        }

    private val ImapResponse.isOk: Boolean
        get() = isTagged && size >= 1 && ImapResponseParser.equalsIgnoreCase(get(0), Responses.OK)
}
