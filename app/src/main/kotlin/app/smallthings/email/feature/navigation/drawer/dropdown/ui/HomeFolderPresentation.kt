package app.smallthings.email.feature.navigation.drawer.dropdown.ui

import app.smallthings.email.android.R
import app.smallthings.email.compat.core.ui.legacy.designsystem.atom.icon.Icons
import app.smallthings.email.feature.mail.folder.FolderRole
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.DisplayFolder
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.MailDisplayFolder
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.UnifiedDisplayFolder

internal fun unifiedName(role: FolderRole) = when (role) {
    FolderRole.INBOX -> R.string.navigation_drawer_dropdown_unified_inbox_title
    FolderRole.OUTBOX -> R.string.navigation_drawer_dropdown_unified_outbox_title
    FolderRole.DRAFTS -> R.string.navigation_drawer_dropdown_unified_drafts_title
    FolderRole.SENT -> R.string.navigation_drawer_dropdown_unified_sent_title
    FolderRole.ARCHIVE -> R.string.navigation_drawer_dropdown_unified_archive_title
    FolderRole.SPAM -> R.string.navigation_drawer_dropdown_unified_spam_title
    FolderRole.TRASH -> R.string.navigation_drawer_dropdown_unified_trash_title
}
internal fun folderIcon(folder: DisplayFolder): Int = when (when (folder) {
    is MailDisplayFolder -> folder.folder.type.name
    is UnifiedDisplayFolder -> folder.role.name
    else -> "REGULAR"
}) {
    "INBOX" -> Icons.Outlined.Inbox
    "OUTBOX" -> Icons.Outlined.Outbox
    "SENT" -> Icons.Outlined.Send
    "TRASH" -> Icons.Outlined.Delete
    "DRAFTS" -> Icons.Outlined.Draft
    "ARCHIVE" -> Icons.Outlined.Archive
    "SPAM" -> Icons.Outlined.Report
    else -> Icons.Outlined.Folder
}
