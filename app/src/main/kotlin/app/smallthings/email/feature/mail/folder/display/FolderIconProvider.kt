package app.smallthings.email.compat.legacy.ui.folder

import app.smallthings.email.android.R
import app.smallthings.email.feature.mail.folder.FolderType

class FolderIconProvider {
    fun getFolderIcon(type: FolderType): Int = when (type) {
        FolderType.INBOX -> R.drawable.ic_inbox
        FolderType.OUTBOX -> R.drawable.ic_outbox
        FolderType.SENT -> R.drawable.ic_send
        FolderType.TRASH -> R.drawable.ic_delete
        FolderType.DRAFTS -> R.drawable.ic_draft
        FolderType.ARCHIVE -> R.drawable.ic_archive
        FolderType.SPAM -> R.drawable.ic_report
        FolderType.REGULAR -> R.drawable.ic_folder
    }
}
