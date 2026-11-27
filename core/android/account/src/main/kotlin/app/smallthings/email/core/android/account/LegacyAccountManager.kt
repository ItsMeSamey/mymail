package app.smallthings.email.core.android.account

import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.account.api.AccountManager

interface LegacyAccountManager : AccountManager<LegacyAccount> {
    /** Reads a published account without waiting. A null result requires authoritative lookup for explicit actions. */
    fun tryGetLoadedAccount(accountId: AccountId): LegacyAccount? = null
}

fun LegacyAccountManager.requireAccount(accountId: AccountId): LegacyAccount =
    findById(accountId) ?: throw LegacyAccountNotFoundException(accountId)

class LegacyAccountNotFoundException(val accountId: AccountId) : IllegalStateException("Account not found: $accountId")
