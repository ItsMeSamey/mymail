package app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity

import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.UnifiedAccountId
import app.smallthings.email.feature.account.avatar.Avatar
import app.smallthings.email.feature.mail.folder.FolderRole
import app.smallthings.email.feature.mail.folder.display.DisplayFolder

sealed interface DisplayAccount {
    val id: AccountId
    val unreadMessageCount: Int
    val starredMessageCount: Int
    val hasError: Boolean
}

internal data class MailDisplayAccount(
    override val id: AccountId,
    val name: String,
    val email: String,
    val color: Int,
    val avatar: Avatar = Avatar.Monogram(
        accountId = id,
        value = "?",
    ),
    val hasAutoExpandFolder: Boolean,
    override val unreadMessageCount: Int,
    override val starredMessageCount: Int,
    override val hasError: Boolean,
) : DisplayAccount

data class UnifiedDisplayAccount(
    override val unreadMessageCount: Int,
    override val starredMessageCount: Int,
    override val hasError: Boolean,
) : DisplayAccount {
    override val id: AccountId = UnifiedAccountId
}

/**
 * A unified folder in the drawer, showing the folder with the given [role] in every account.
 */
internal data class UnifiedDisplayFolder(
    val role: FolderRole,
    override val unreadMessageCount: Int,
    override val starredMessageCount: Int,
) : DisplayFolder {
    override val folderId: String = idOf(role)
    override val accountId: AccountId = UnifiedAccountId

    companion object {
        fun idOf(role: FolderRole): String = "unified_${role.name.lowercase()}"
    }
}
