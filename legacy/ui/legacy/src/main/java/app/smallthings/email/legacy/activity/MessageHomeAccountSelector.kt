package app.smallthings.email.legacy.activity

import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.search.legacy.LocalMessageSearch

internal fun LocalMessageSearch.resolveAccount(
    currentAccount: LegacyAccount?,
    accountManager: LegacyAccountManager,
): LegacyAccount? {
    return if (searchAllAccounts()) {
        null
    } else {
        accountIds.singleOrNull()
            ?.let { accountManager.findById(it) }
            ?: currentAccount
    }
}
