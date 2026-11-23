package app.smallthings.email.feature.account.usecase

import app.smallthings.email.feature.account.AccountId

/**
 * Deletes the specified account.
 */
fun interface DeleteAccount {
    suspend operator fun invoke(accountId: AccountId)
}
