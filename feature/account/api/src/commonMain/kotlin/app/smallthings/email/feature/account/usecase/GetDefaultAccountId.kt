package app.smallthings.email.feature.account.usecase

import app.smallthings.email.feature.account.AccountId

/**
 * Returns the default account id.
 */
fun interface GetDefaultAccountId {
    operator fun invoke(): AccountId?
}
