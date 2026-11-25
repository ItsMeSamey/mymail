package app.smallthings.email.feature.account.settings.api

import app.smallthings.email.feature.account.AccountId

interface BackgroundAccountRemover {
    fun removeAccountAsync(accountId: AccountId)

    /** Resume an observed removal without marking the current occupant of this UUID. */
    fun resumeAccountRemovalAsync(accountId: AccountId, removalId: String?)
}
