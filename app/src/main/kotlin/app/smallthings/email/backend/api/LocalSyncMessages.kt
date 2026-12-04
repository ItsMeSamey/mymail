package app.smallthings.email.legacy.backend.api

/** Local folder snapshot used to filter remote headers and reconcile deletions during a poll. */
internal class LocalSyncMessages(folder: BackendFolder, config: SyncConfig) {
    private val earliestTimestamp = config.earliestPollDate?.time
    private val effectiveDates = earliestTimestamp?.let { folder.getAllMessagesAndEffectiveDates() }

    val serverIds: Set<String> = when {
        !config.syncRemoteDeletions -> emptySet()
        effectiveDates != null -> effectiveDates.keys
        else -> folder.getMessageServerIds()
    }

    fun isWithinDateWindow(serverId: String?): Boolean {
        val cutoff = earliestTimestamp ?: return true
        val date = effectiveDates?.get(serverId) ?: return true
        return date >= cutoff
    }
}
