package app.smallthings.email.feature.mail.folder.display

import app.smallthings.email.piisafe.annotation.PiiSafe
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.api.Folder

interface DisplayFolder {
    val accountId: AccountId
    val folderId: String
    val unreadMessageCount: Int
    val starredMessageCount: Int
}

@PiiSafe.HasPii
data class MailDisplayFolder(
    override val accountId: AccountId,
    val folder: Folder,
    override val unreadMessageCount: Int,
    override val starredMessageCount: Int,
    val isInTopGroup: Boolean = false,
) : DisplayFolder {
    override val folderId: String = createMailDisplayAccountFolderId(accountId, folder.id)
}

fun createMailDisplayAccountFolderId(accountId: AccountId, folderId: Long): String {
    return "${accountId}_$folderId"
}
