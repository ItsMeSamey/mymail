package app.smallthings.email.feature.navigation.drawer.dropdown.ui.common

import app.smallthings.email.feature.account.avatar.Avatar
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.DisplayAccount
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.MailDisplayAccount
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.UnifiedDisplayAccount

internal fun getDisplayAccountAvatar(account: DisplayAccount): Avatar = when (account) {
    is UnifiedDisplayAccount -> Avatar.Icon(accountId = account.id, name = "group")
    is MailDisplayAccount -> account.avatar
}
