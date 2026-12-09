package app.smallthings.email.feature.mail.folder

/**
 * The role of a special folder in a mail account, such as the inbox or the sent folder.
 *
 * A mail account has at most one folder per role. Regular folders have no role.
 */
public enum class FolderRole(internal val folderType: FolderType) {
    INBOX(FolderType.INBOX),
    OUTBOX(FolderType.OUTBOX),
    DRAFTS(FolderType.DRAFTS),
    SENT(FolderType.SENT),
    ARCHIVE(FolderType.ARCHIVE),
    SPAM(FolderType.SPAM),
    TRASH(FolderType.TRASH),
}
