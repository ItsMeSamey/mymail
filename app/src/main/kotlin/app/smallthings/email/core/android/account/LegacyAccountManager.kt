package app.smallthings.email.core.android.account

import app.smallthings.email.feature.account.AccountId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import app.smallthings.email.feature.mail.account.api.AccountManager

interface LegacyAccountManager : AccountManager<LegacyAccount> {
    /** Reads a published account without waiting. A null result requires authoritative lookup for explicit actions. */
    fun tryGetLoadedAccount(accountId: AccountId): LegacyAccount? = null

    /** Committed overview choices and their process-local revisions. */
    fun observeOverviewChoices(accountId: AccountId): Flow<AccountOverviewChoices?> = flowOf(null)

    /** Updates one overview field only if its exact displayed revision is still current. */
    fun saveOverviewChoiceSync(
        accountId: AccountId,
        field: AccountOverviewChoiceField,
        displayed: AccountOverviewChoice,
        value: String,
    ): Boolean = false
}

fun LegacyAccountManager.requireAccount(accountId: AccountId): LegacyAccount =
    findById(accountId) ?: throw LegacyAccountNotFoundException(accountId)

class LegacyAccountNotFoundException(val accountId: AccountId) : IllegalStateException("Account not found: $accountId")
