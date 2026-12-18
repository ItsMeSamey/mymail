package app.smallthings.email.legacy.backend.api

import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.legacy.logging.Log
import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.mail.MessageDownloadState

/** One serial fetch pass. Both providers deliver callbacks inline, in response order. */
internal class PollBodies<M : Message>(
    private val folder: String,
    private val config: SyncConfig,
    private val listener: SyncListener,
    private val total: Int,
    private val pop3: Boolean,
    private val isOld: (M) -> Boolean,
) {
    val small = ArrayList<M>()
    val large = ArrayList<M>()
    private var completed = 0
    var downloaded = 0
        private set

    init {
        listener.syncProgress(folder, 0, total)
    }

    // The table comes from Rust once per process. No per-message JNI or retained native handles.
    fun envelope(message: M, first: Boolean = true) {
        try {
            val deleted = message.isSet(Flag.DELETED)
            val outside = !deleted && pop3 && message.olderThan(config.earliestPollDate)
            val limit = config.maximumAutoDownloadMessageSize
            val over = !deleted && !outside && limit > 0 && message.size > limit
            when (FolderDownloadPlan.pollAction(0, deleted, outside, over)) {
                0 -> progress(first)
                1 -> small.add(message)
                2 -> large.add(message)
                else -> error("Invalid envelope action")
            }
        } catch (e: Exception) {
            Log.e("PollBodies", e, "Could not classify fetched envelope")
        }
    }

    fun popState(message: M): MessageDownloadState {
        val limit = config.maximumAutoDownloadMessageSize
        val retr = message.isSet(Flag.X_DOWNLOADED_FULL)
        return when (FolderDownloadPlan.pollAction(16, retr, limit == 0, !retr && message.size < limit)) {
            0 -> MessageDownloadState.PARTIAL
            1 -> MessageDownloadState.FULL
            else -> error("Invalid POP3 download state")
        }
    }

    fun saved(message: M, first: Boolean = true, seen: Boolean = false) {
        val action = FolderDownloadPlan.pollAction(8, pop3, first, seen)
        if (action and 2 != 0) downloaded++
        progress(action and 1 != 0)
        listener.syncNewMessage(folder, message.uid, isOld(message))
    }

    fun progress(advance: Boolean = true) {
        if (advance) completed++
        listener.syncProgress(folder, completed, total)
    }
}
