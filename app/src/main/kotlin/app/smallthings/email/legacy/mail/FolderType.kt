package app.smallthings.email.legacy.mail

import androidx.annotation.Discouraged

@Discouraged(
    message = "Use app.smallthings.email.feature.mail.folder.api.FolderType instead",
)
enum class FolderType {
    REGULAR,
    INBOX,
    OUTBOX,
    DRAFTS,
    SENT,
    TRASH,
    SPAM,
    ARCHIVE,
}
