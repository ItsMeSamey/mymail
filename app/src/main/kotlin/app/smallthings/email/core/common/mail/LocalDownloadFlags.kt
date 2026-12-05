package app.smallthings.email.core.common.mail

/** Facts a stored row contributes to a folder download plan. Missing UIDs have no stored flags. */
enum class LocalDownloadFlags(internal val wire: Int) {
    PRESENT(1),
    DELETED(3),
    DOWNLOADED(5),
    DELETED_AND_DOWNLOADED(7),
    ;

    companion object {
        fun from(flags: Set<Flag>, deleted: Boolean = false): LocalDownloadFlags {
            val downloaded = Flag.X_DOWNLOADED_PARTIAL in flags || Flag.X_DOWNLOADED_FULL in flags
            return if (deleted || Flag.DELETED in flags) {
                if (downloaded) DELETED_AND_DOWNLOADED else DELETED
            } else {
                if (downloaded) DOWNLOADED else PRESENT
            }
        }
    }
}
