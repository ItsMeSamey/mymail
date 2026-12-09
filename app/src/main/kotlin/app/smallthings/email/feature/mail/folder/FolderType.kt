package app.smallthings.email.feature.mail.folder

/**
 * Folder kinds in Android declaration order. Database keys are stable, case-sensitive strings,
 * not enum ordinals, Rust wire IDs, or localized folder names.
 */
public enum class FolderType(val databaseValue: String, internal val nativeRole: Int) {
    REGULAR("regular", 0),
    INBOX("inbox", 1),
    OUTBOX("outbox", 7),
    SENT("sent", 4),
    TRASH("trash", 6),
    DRAFTS("drafts", 3),
    ARCHIVE("archive", 2),
    SPAM("spam", 5);

    /** Only the local sending queue is an Outbox. */
    internal val remoteType: FolderType get() = if (this == OUTBOX) REGULAR else this

    companion object {
        // mail_backend::folder_roles::Role has a different order from the Android enum.
        private val byNativeRole = entries.sortedBy(FolderType::nativeRole)
        internal fun fromNativeRole(id: Int): FolderType = byNativeRole[id]

        private val byDatabaseValue = entries.associateBy(FolderType::databaseValue)

        @JvmStatic
        fun fromDatabaseValue(value: String): FolderType =
            byDatabaseValue[value] ?: throw AssertionError("Unknown folder type: $value")
    }
}
