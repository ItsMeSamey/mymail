package app.smallthings.email.compat.legacy.ui.folder

import app.smallthings.email.android.R

import android.content.res.Resources
import app.smallthings.email.feature.mail.folder.api.Folder
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.mail.folder.api.RemoteFolder

class FolderNameFormatter(private val resources: Resources) {
    fun displayName(folder: Folder): String {
        return if (folder.isLocalOnly) {
            localFolderDisplayName(folder)
        } else {
            remoteFolderDisplayName(folder)
        }
    }

    private fun localFolderDisplayName(folder: Folder) = when (folder.type) {
        FolderType.OUTBOX -> resources.getString(R.string.special_mailbox_name_outbox)
        FolderType.DRAFTS -> resources.getString(R.string.special_mailbox_name_drafts)
        FolderType.SENT -> resources.getString(R.string.special_mailbox_name_sent)
        FolderType.TRASH -> resources.getString(R.string.special_mailbox_name_trash)
        else -> folder.name
    }

    private fun remoteFolderDisplayName(folder: Folder) = when (folder.type) {
        FolderType.INBOX -> resources.getString(R.string.special_mailbox_name_inbox)
        else -> folder.name
    }

    fun displayName(folder: RemoteFolder) = when (folder.type) {
        FolderType.INBOX -> resources.getString(R.string.special_mailbox_name_inbox)
        else -> folder.name
    }
}

// Stable codes consumed by the native Home menu. They are not FolderType ordinals.
internal fun FolderType.iconCode(): Int = when (this) {
    FolderType.REGULAR -> 0
    FolderType.INBOX -> 1
    FolderType.OUTBOX -> 2
    FolderType.SENT -> 3
    FolderType.TRASH -> 4
    FolderType.DRAFTS -> 5
    FolderType.ARCHIVE -> 6
    FolderType.SPAM -> 7
}

internal fun folderDrawable(code: Int): Int = when (code) {
    1 -> R.drawable.ic_inbox
    2 -> R.drawable.ic_outbox
    3 -> R.drawable.ic_send
    4 -> R.drawable.ic_delete
    5 -> R.drawable.ic_draft
    6 -> R.drawable.ic_archive
    7 -> R.drawable.ic_report
    else -> R.drawable.ic_folder
}

internal fun FolderType.drawableResource(): Int = folderDrawable(iconCode())
