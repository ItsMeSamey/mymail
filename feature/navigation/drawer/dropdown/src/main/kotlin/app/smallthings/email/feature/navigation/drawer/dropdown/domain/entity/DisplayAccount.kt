package app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity

import app.smallthings.email.feature.account.AccountId

sealed interface DisplayAccount {
    val id: AccountId
    val unreadMessageCount: Int
    val starredMessageCount: Int
    val hasError: Boolean
}
