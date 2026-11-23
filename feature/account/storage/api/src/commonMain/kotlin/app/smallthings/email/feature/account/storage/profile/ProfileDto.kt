package app.smallthings.email.feature.account.storage.profile

import app.smallthings.email.feature.account.Account
import app.smallthings.email.feature.account.AccountId

data class ProfileDto(
    override val id: AccountId,
    val name: String,
    val color: Int,
    val avatar: AvatarDto,
) : Account
