package app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity

import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.UnifiedAccountId

data class UnifiedDisplayAccount(
    override val unreadMessageCount: Int,
    override val starredMessageCount: Int,
    override val hasError: Boolean,
) : DisplayAccount {
    override val id: AccountId = UnifiedAccountId
}
