package app.smallthings.email.feature.account.profile

import app.smallthings.email.feature.account.Account
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.avatar.Avatar

/**
 * Data class representing an account profile.
 *
 * @property id The unique identifier of the account profile.
 * @property name The name of the account.
 * @property color The color associated with the account.
 * @property avatar The [Avatar] representing the avatar of the account.
 */
data class AccountProfile(
    override val id: AccountId,
    val name: String,
    val color: Int,
    val avatar: Avatar,
) : Account
