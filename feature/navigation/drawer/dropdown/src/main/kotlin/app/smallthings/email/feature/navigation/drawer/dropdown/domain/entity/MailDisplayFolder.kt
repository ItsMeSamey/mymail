package app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity

import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.api.Folder
import app.smallthings.email.feature.mail.folder.api.FolderPathDelimiter

internal data class MailDisplayFolder(
    override val accountId: AccountId,
    val folder: Folder,
    val isInTopGroup: Boolean,
    override val unreadMessageCount: Int,
    override val starredMessageCount: Int,
    override val pathDelimiter: FolderPathDelimiter,
    val isPlaceholder: Boolean = false,
) : DisplayFolder {
    override val folderId: String = createMailDisplayAccountFolderId(accountId, folder.id)
}

fun createMailDisplayAccountFolderId(accountId: AccountId, folderId: Long): String {
    return "${accountId}_$folderId"
}
