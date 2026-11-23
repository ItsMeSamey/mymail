package app.smallthings.email.feature.account.settings.api

import app.smallthings.email.feature.account.AccountId

interface BackgroundAccountRemover {
    fun removeAccountAsync(accountId: AccountId)
}
