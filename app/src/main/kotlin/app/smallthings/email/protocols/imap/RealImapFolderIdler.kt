package app.smallthings.email.legacy.mail.store.imap

import app.smallthings.email.backend.MailBackend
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
    private var state = 0
    private var current: ImapConnection? = null
    private var refreshTimer: IdleRefreshTimer? = null
    private var ticket = 0L

    override fun idle(): IdleResult {
        if (advance(RESET) == STOPPED) return IdleResult.STOPPED
        val folder = imapStore.getFolder(folderServerId)
        try {
            folder.open(OpenMode.READ_ONLY)
            val connection = checkNotNull(connectionProvider.getConnection(folder))
            synchronized(this) { current = connection }
            try {
                if (advance(RESET) == STOPPED) return IdleResult.STOPPED
                if (!connection.isIdleCapable) return IdleResult.NOT_SUPPORTED
                return listen(connection)
            } catch (e: Exception) {
                // Do not return a socket with an unfinished command to the pool.
                try { detach() } finally { connection.close() }
                throw e
            }
        } finally {
            try { detach() } finally { folder.close() }
        }
    }

    @Synchronized
    private fun detach() {
        current = null
        advance(RESET)
    }

    override fun refresh() = request(REFRESH)
    override fun stop() = request(STOP)

    @Synchronized
    private fun request(event: Int, owner: Long? = null) {
        if (owner != null && owner != ticket) return
        try {
            advance(event)
        } catch (_: IOException) {
            // Unblock the reader if DONE cannot be delivered.
            current?.close()
        }
    }

    private fun listen(connection: ImapConnection): IdleResult {
        while (advance(RESET) != STOPPED) {
            connection.setSocketDefaultReadTimeout()
            val tag = connection.sendCommand("IDLE", false)
            var ready = false
            while (true) {
                // The continuation is read with the original wake lock. All
                // subsequent blocking reads run without holding it.
                if (ready) wakeLock.release()
                val event = try {
                    readEvent(connection, tag)
                } finally {
                    if (ready) wakeLock.acquire()
                }
                if (event == CONTINUE) ready = true
                when (advance(event)) {
                    RESTART -> break
                    STOPPED -> return IdleResult.STOPPED
                    SYNC -> return IdleResult.SYNC
                    UNSUPPORTED -> return IdleResult.NOT_SUPPORTED
                    FAIL -> throw MessagingException("Received non-OK response to IDLE command")
                }
            }
        }
        return IdleResult.STOPPED
    }

    // Ignore unrelated status traffic without rearming the alarm or cycling a wake lock.
    private fun readEvent(connection: ImapConnection, tag: String): Int {
        while (true) {
            val response = connection.readResponse()
            val matches = response.tag == tag
            val continuation = !matches && response.isContinuationRequested
            val event = MailBackend.idleReceipt(
                matches, matches && response.isOk, continuation, !matches && !continuation && response.isRelevant,
            )
            if (event != IGNORE) return event
        }
    }

    @Synchronized
    private fun advance(event: Int): Int {
        val transition = transitions[event * 16 + state].toInt()
        state = transition and 15
        val action = transition ushr 4
        when (action) {
            ARM -> {
                val timeout = idleRefreshTimeoutProvider.idleRefreshTimeoutMs
                val socketTimeout = timeout.coerceIn(1L, Int.MAX_VALUE - SOCKET_EXTRA_TIMEOUT_MS)
                checkNotNull(current).setSocketReadTimeout((socketTimeout + SOCKET_EXTRA_TIMEOUT_MS).toInt())
                val owner = ++ticket
                refreshTimer = idleRefreshManager.startTimer(timeout) { request(REFRESH, owner) }
            }
            DONE -> {
                disarm()
                val connection = checkNotNull(current)
                synchronized(connection) {
                    if (connection.isConnected) {
                        connection.setSocketDefaultReadTimeout()
                        connection.sendContinuation("DONE")
                    }
                }
            }
            RESTART, STOPPED, SYNC, UNSUPPORTED, FAIL -> {
                disarm()
                if (event == OK || event == FAILED) current?.setSocketDefaultReadTimeout()
            }
        }
        return action
    }

    private fun disarm() {
        val timer = refreshTimer ?: return
        refreshTimer = null
        ticket++
        try {
            timer.cancel()
        } catch (e: RuntimeException) {
            if (e is java.util.concurrent.CancellationException) throw e
            Log.w(TAG, "Failed to cancel retired IDLE timer")
        }
    }

    private companion object {
        val transitions by lazy { MailBackend.idleTransitions() }
        const val CONTINUE = 0
        const val IGNORE = 7
        const val REFRESH = 2
        const val STOP = 3
        const val OK = 4
        const val FAILED = 5
        const val RESET = 6

        const val ARM = 1
        const val DONE = 2
        const val RESTART = 3
        const val SYNC = 4
        const val STOPPED = 5
        const val UNSUPPORTED = 6
        const val FAIL = 7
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
