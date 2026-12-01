package app.smallthings.email.feature.mail.message.list.ui.state

import androidx.annotation.ColorInt
import app.smallthings.email.feature.account.AccountId

/**
 * The minimum representation of an account with its unique identifier and associated display color.
 *
 * @param id The unique identifier for the account.
 * @param color The color assigned to the account for UI differentiation.
 */
data class Account(
    val id: AccountId,
    @ColorInt val color: Int,
)
