package app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity

import app.smallthings.email.piisafe.annotation.PiiSafe

import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.api.Folder
import app.smallthings.email.feature.mail.folder.api.FolderPathDelimiter

internal const val PLACEHOLDER_FOLDER_ID_PREFIX = "placeholder:"

@PiiSafe.HasPii
internal data class MailDisplayFolder(
    override val accountId: AccountId,
    val folder: Folder,
    val isInTopGroup: Boolean,
    override val unreadMessageCount: Int,
    override val starredMessageCount: Int,
    override val pathDelimiter: FolderPathDelimiter,
    val isPlaceholder: Boolean = false,
) : DisplayFolder {
    override val folderId: String = if (isPlaceholder) {
        "$PLACEHOLDER_FOLDER_ID_PREFIX${accountId}:${folder.name}"
    } else {
        createMailDisplayAccountFolderId(accountId, folder.id)
    }
}

fun createMailDisplayAccountFolderId(accountId: AccountId, folderId: Long): String {
    return "${accountId}_$folderId"
}
