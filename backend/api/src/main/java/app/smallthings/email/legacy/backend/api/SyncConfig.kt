package app.smallthings.email.legacy.backend.api

import java.util.Date
import app.smallthings.email.core.common.mail.Flag

data class SyncConfig(
    val expungePolicy: ExpungePolicy,
    val earliestPollDate: Date?,
    val syncRemoteDeletions: Boolean,
    val maximumAutoDownloadMessageSize: Int,
    val defaultVisibleLimit: Int,
    val syncFlags: Set<Flag>,
) {
    enum class ExpungePolicy {
        IMMEDIATELY,
        MANUALLY,
        ON_POLL,
    }
}
