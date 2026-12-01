package app.smallthings.email.feature.account.settings.impl.domain.usecase

import kotlinx.coroutines.flow.firstOrNull
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountRepository
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract.UseCase

internal class GetLegacyAccount(
    private val repository: LegacyAccountRepository,
) : UseCase.GetLegacyAccount {
    override suspend fun invoke(
        accountId: AccountId,
    ): Outcome<LegacyAccount, AccountSettingsDomainContract.AccountSettingError> {
        val account = repository.observeById(accountId).firstOrNull()
        if (account != null) {
            return Outcome.success(account)
        }
        return Outcome.failure(AccountSettingsDomainContract.AccountSettingError.NotFound("Account not found"))
    }
}
