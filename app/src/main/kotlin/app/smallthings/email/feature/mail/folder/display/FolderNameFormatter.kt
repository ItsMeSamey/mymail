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

internal fun FolderType.drawableResource(): Int = folderDrawable(homeIconCode)
