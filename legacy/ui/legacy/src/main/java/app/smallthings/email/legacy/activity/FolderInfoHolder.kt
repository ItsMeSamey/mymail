package app.smallthings.email.legacy.activity

import app.smallthings.email.compat.legacy.ui.folder.FolderNameFormatter
import app.smallthings.email.legacy.mailstore.LocalFolder
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.feature.mail.folder.api.Folder
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.legacy.mail.FolderType as StoreFolderType

class FolderInfoHolder(
    folderNameFormatter: FolderNameFormatter,
    localFolder: LocalFolder,
    account: LegacyAccount,
) {
    @JvmField
    val databaseId = localFolder.databaseId

    val serverId = localFolder.serverId

    val isOutbox = localFolder.type == StoreFolderType.OUTBOX

    @JvmField
    val displayName = folderNameFormatter.displayName(
        Folder(
            id = databaseId,
            name = localFolder.name,
            type = when {
                databaseId == account.inboxFolderId -> FolderType.INBOX
                isOutbox -> FolderType.OUTBOX
                databaseId == account.archiveFolderId -> FolderType.ARCHIVE
                databaseId == account.draftsFolderId -> FolderType.DRAFTS
                databaseId == account.sentFolderId -> FolderType.SENT
                databaseId == account.spamFolderId -> FolderType.SPAM
                databaseId == account.trashFolderId -> FolderType.TRASH
                else -> FolderType.REGULAR
            },
            isLocalOnly = localFolder.isLocalOnly,
        ),
    )

    @JvmField
    var loading = false

    @JvmField
    var moreMessages = localFolder.hasMoreMessages()

}
