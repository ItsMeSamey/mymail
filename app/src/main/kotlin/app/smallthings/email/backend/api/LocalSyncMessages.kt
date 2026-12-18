package app.smallthings.email.legacy.backend.api

import app.smallthings.email.legacy.mail.Message

/** Snapshot local dates/identities at the protocol's original point, before network callbacks. */
internal class LocalSyncMessages(private val folder: BackendFolder, private val config: SyncConfig) {
    private val earliestTimestamp = config.earliestPollDate?.time
    private val effectiveDates = earliestTimestamp?.let { folder.getAllMessagesAndEffectiveDates() }

    private val serverIds: Set<String> = when {
        !config.syncRemoteDeletions -> emptySet()
        effectiveDates != null -> effectiveDates.keys
        else -> folder.getMessageServerIds()
    }

    // Both protocol adapters use the same sequence window and reconciliation policy. Keep
    // opaque POP IDs and the original message objects on the JVM; never coerce them to IMAP UIDs.
    fun <M : Message> headers(
        folderId: String,
        count: Int,
        listener: SyncListener,
        fetch: (Int, Int) -> List<M>,
        probeEarlier: (Int) -> Boolean,
        observe: (M, Boolean) -> Unit = { _, _ -> },
    ): List<M> {
        val start = FolderDownloadPlan.pollStart(count, folder.visibleLimit, config.defaultVisibleLimit)
        if (start == 0) throw Exception("Message count $count for folder $folderId")

        val retained = ArrayList<M>()
        val seen = HashSet<String?>()
        if (count > 0) {
            listener.syncHeadersStarted(folderId)
            val messages = fetch(start, count)
            val total = messages.size
            if (earliestTimestamp == null) retained.ensureCapacity(total)
            var completed = 0
            for (message in messages) {
                completed++
                listener.syncHeadersProgress(folderId, completed, total)
                val included = isWithinDateWindow(message.uid)
                observe(message, included)
                if (included) {
                    retained.add(message)
                    seen.add(message.uid)
                }
            }
            listener.syncHeadersFinished(folderId, completed, seen.size)
        }

        // Reconcile only a completed header pass. Preserve local iteration order and publish
        // removal callbacks only after the store has committed the entire batch.
        val unknown = folder.getMoreMessages() == BackendFolder.MoreMessages.UNKNOWN
        val missing = if (serverIds.isEmpty()) emptyList() else serverIds.filterNot { it in seen }
        val removed = missing.isNotEmpty()
        if (removed) {
            folder.destroyMessages(missing)
            for (uid in missing) listener.syncRemovedMessage(folderId, uid)
        }
        FolderDownloadPlan.updatePage(folder, start, unknown, removed, probeEarlier)
        return retained
    }

    private fun isWithinDateWindow(serverId: String?): Boolean {
        val cutoff = earliestTimestamp ?: return true
        val date = effectiveDates?.get(serverId) ?: return true
        return date >= cutoff
    }
}
