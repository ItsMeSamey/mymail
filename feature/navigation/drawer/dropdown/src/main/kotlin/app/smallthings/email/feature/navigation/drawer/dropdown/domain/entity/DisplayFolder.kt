package app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity

import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.api.FolderPathDelimiter

internal interface DisplayFolder {
    val accountId: AccountId
    val folderId: String
    val unreadMessageCount: Int
    val starredMessageCount: Int
    val pathDelimiter: FolderPathDelimiter
}
