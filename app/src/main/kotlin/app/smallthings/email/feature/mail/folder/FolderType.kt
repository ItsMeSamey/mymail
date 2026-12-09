package app.smallthings.email.feature.mail.folder

/**
 * Folder kinds in Android declaration order. Database keys are stable, case-sensitive strings,
 * not enum ordinals, Rust wire IDs, or localized folder names.
 */
public enum class FolderType(val databaseValue: String) {
    REGULAR("regular"),
    INBOX("inbox"),
    OUTBOX("outbox"),
    SENT("sent"),
    TRASH("trash"),
    DRAFTS("drafts"),
    ARCHIVE("archive"),
    SPAM("spam");

    companion object {
        private val byDatabaseValue = entries.associateBy(FolderType::databaseValue)

        @JvmStatic
        fun fromDatabaseValue(value: String): FolderType =
            byDatabaseValue[value] ?: throw AssertionError("Unknown folder type: $value")
    }
}
