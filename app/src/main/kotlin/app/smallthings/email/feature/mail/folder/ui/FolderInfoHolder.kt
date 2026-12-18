package app.smallthings.email.legacy.activity

import app.smallthings.email.compat.legacy.mailstore.FolderTypeMapper
import app.smallthings.email.compat.legacy.ui.folder.FolderNameFormatter
import app.smallthings.email.legacy.mailstore.LocalFolder
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.feature.mail.folder.api.Folder
import app.smallthings.email.feature.mail.folder.FolderType

class FolderInfoHolder(
    folderNameFormatter: FolderNameFormatter,
    localFolder: LocalFolder,
    account: LegacyAccount,
) {
    @JvmField
    val databaseId = localFolder.databaseId

    val serverId = localFolder.serverId

    val isOutbox = localFolder.type == FolderType.OUTBOX

    @JvmField
    val displayName = folderNameFormatter.displayName(
        Folder(
            id = databaseId,
            name = localFolder.name,
            type = FolderTypeMapper.titleTypeOf(account, databaseId, isOutbox),
            isLocalOnly = localFolder.isLocalOnly,
        ),
    )

    @JvmField
    var moreMessages = localFolder.hasMoreMessages()

}
