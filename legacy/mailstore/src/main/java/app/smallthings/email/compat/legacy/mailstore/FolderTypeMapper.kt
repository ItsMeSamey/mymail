package app.smallthings.email.compat.legacy.mailstore

import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.feature.mail.folder.FolderType

object FolderTypeMapper {

    fun folderTypeOf(account: LegacyAccount, folderId: Long) = when (folderId) {
        account.inboxFolderId -> FolderType.INBOX
        account.sentFolderId -> FolderType.SENT
        account.trashFolderId -> FolderType.TRASH
        account.draftsFolderId -> FolderType.DRAFTS
        account.archiveFolderId -> FolderType.ARCHIVE
        account.spamFolderId -> FolderType.SPAM
        else -> FolderType.REGULAR
    }
}
