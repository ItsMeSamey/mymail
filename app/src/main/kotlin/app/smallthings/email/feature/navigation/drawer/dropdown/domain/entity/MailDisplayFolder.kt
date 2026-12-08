package app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity

import app.smallthings.email.piisafe.annotation.PiiSafe
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.api.Folder

@PiiSafe.HasPii
internal data class MailDisplayFolder(
    override val accountId: AccountId,
    val folder: Folder,
    override val unreadMessageCount: Int,
    override val starredMessageCount: Int,
) : DisplayFolder {
    override val folderId: String = createMailDisplayAccountFolderId(accountId, folder.id)
}

fun createMailDisplayAccountFolderId(accountId: AccountId, folderId: Long): String {
    return "${accountId}_$folderId"
}
