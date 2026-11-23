package app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity

import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.avatar.Avatar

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
