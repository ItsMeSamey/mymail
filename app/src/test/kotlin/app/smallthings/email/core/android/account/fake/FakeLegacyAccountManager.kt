package app.smallthings.email.core.android.account.fake

import app.smallthings.email.core.android.account.AccountOverviewChoice
import app.smallthings.email.core.android.account.AccountOverviewChoiceField
import app.smallthings.email.core.android.account.AccountOverviewChoices
import app.smallthings.email.core.android.account.BoundAccount
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.feature.account.AccountId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.feature.mail.account.fake.FakeAccountManager

/**
 * In-memory [LegacyAccountManager] for tests. See [FakeAccountManager].
 */
open class FakeLegacyAccountManager(
    initialAccounts: List<LegacyAccount> = emptyList(),
) : FakeAccountManager<LegacyAccount>(initialAccounts), LegacyAccountManager {
    private val overviewChoices = MutableStateFlow(
        initialAccounts.associate { it.id to AccountOverviewChoices.bind(it) },
    )

    private val lifetimes = mutableMapOf<AccountId, Any>()

    override fun bindAccount(accountId: AccountId): BoundAccount? {
        val account = findById(accountId) ?: return null
        val lifetime = lifetimes.getOrPut(accountId) { Any() }
        return BoundAccount(
            account = account,
            isCurrent = { lifetimes[accountId] === lifetime },
            updateSync = { transform ->
                if (lifetimes[accountId] === lifetime) updateSync(accountId, transform) else null
            },
        )
    }

    override fun observeOverviewChoices(accountId: AccountId) =
        overviewChoices.map { it[accountId] }.distinctUntilChanged()

    override fun saveOverviewChoiceSync(
        accountId: AccountId,
        field: AccountOverviewChoiceField,
        displayed: AccountOverviewChoice,
        value: String,
    ): Boolean {
        if (overviewChoices.value[accountId]?.get(field) !== displayed) return false
        return updateSync(accountId) { field.update(it, value) } != null
    }

    override fun replace(account: LegacyAccount) {
        super.replace(account)
        val previous = overviewChoices.value
        overviewChoices.value = previous + (account.id to AccountOverviewChoices.bind(account, previous[account.id]))
    }

    override fun remove(accountId: AccountId) {
        lifetimes.remove(accountId)
        super.remove(accountId)
        overviewChoices.value -= accountId
    }
}
