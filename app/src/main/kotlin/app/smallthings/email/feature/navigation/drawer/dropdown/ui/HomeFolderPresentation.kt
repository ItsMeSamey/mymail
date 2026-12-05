package app.smallthings.email.feature.navigation.drawer.dropdown.ui

import android.content.Context
import app.smallthings.email.compat.legacy.ui.folder.FolderNameFormatter
import app.smallthings.email.android.R
import app.smallthings.email.compat.core.ui.legacy.designsystem.atom.icon.Icons
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.FolderRole
import app.smallthings.email.feature.mail.folder.FolderType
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
internal fun folderIconCode(folder: DisplayFolder): Int = when (folder) {
    is MailDisplayFolder -> when (folder.folder.type) {
        FolderType.REGULAR -> 0
        FolderType.INBOX -> 1
        FolderType.OUTBOX -> 2
        FolderType.SENT -> 3
        FolderType.TRASH -> 4
        FolderType.DRAFTS -> 5
        FolderType.ARCHIVE -> 6
        FolderType.SPAM -> 7
    }
    is UnifiedDisplayFolder -> when (folder.role) {
        FolderRole.INBOX -> 1
        FolderRole.OUTBOX -> 2
        FolderRole.SENT -> 3
        FolderRole.TRASH -> 4
        FolderRole.DRAFTS -> 5
        FolderRole.ARCHIVE -> 6
        FolderRole.SPAM -> 7
    }
    else -> 0
}

internal fun folderIcon(folder: DisplayFolder): Int = folderIcon(folderIconCode(folder))

internal fun folderIcon(code: Int): Int = when (code) {
    1 -> Icons.Outlined.Inbox
    2 -> Icons.Outlined.Outbox
    3 -> Icons.Outlined.Send
    4 -> Icons.Outlined.Delete
    5 -> Icons.Outlined.Draft
    6 -> Icons.Outlined.Archive
    7 -> Icons.Outlined.Report
    else -> Icons.Outlined.Folder
}

internal fun DisplayFolder.isChoiceFor(account: AccountId?): Boolean =
    accountId == account && (this is UnifiedDisplayFolder || this is MailDisplayFolder && !isPlaceholder)

internal fun DrawerContract.State.folderChoices(): Map<String, DisplayFolder>? {
    val choices = LinkedHashMap<String, DisplayFolder>()
    for (folder in folders) {
        if (!folder.isChoiceFor(selectedAccountId)) continue
        if (choices.put(folder.folderId, folder) != null) return null
    }
    return choices
}

internal class HomeFolderNames(private val context: Context) {
    private val names = FolderNameFormatter(context.resources)

    fun label(folder: DisplayFolder): String = when (folder) {
        is MailDisplayFolder -> names.displayName(folder.folder)
        is UnifiedDisplayFolder -> context.getString(unifiedName(folder.role))
        else -> error("Unsupported folder choice")
    }
}
