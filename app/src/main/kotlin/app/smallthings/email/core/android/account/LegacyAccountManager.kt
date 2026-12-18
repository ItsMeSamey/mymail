package app.smallthings.email.core.android.account

import app.smallthings.email.feature.account.AccountId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import app.smallthings.email.feature.mail.account.api.AccountManager

interface LegacyAccountManager : AccountManager<LegacyAccount> {
    /** Moves within the displayed account order if that order still matches the store. */
    fun moveVisibleAccount(accountId: AccountId, position: Int, displayed: List<AccountId>) {
        val all = findAll()
        if (all.filter { it.isFinishedSetup }.map { it.id } != displayed || accountId !in displayed) return
        val target = displayed.getOrNull(position) ?: return
        moveAccount(accountId, all.indexOfFirst { it.id == target })
    }

    /** Captures the account and a writer valid until this account is removed. */
    fun bindAccount(accountId: AccountId): BoundAccount? = null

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

/** A process-local snapshot. Its writer receives the latest account from the same lifetime. */
class BoundAccount internal constructor(
    val account: LegacyAccount,
    val isCurrent: () -> Boolean,
    val updateSync: ((LegacyAccount) -> LegacyAccount) -> LegacyAccount?,
)

fun LegacyAccountManager.requireAccount(accountId: AccountId): LegacyAccount =
    findById(accountId) ?: throw LegacyAccountNotFoundException(accountId)

class LegacyAccountNotFoundException(val accountId: AccountId) : IllegalStateException("Account not found: $accountId")
