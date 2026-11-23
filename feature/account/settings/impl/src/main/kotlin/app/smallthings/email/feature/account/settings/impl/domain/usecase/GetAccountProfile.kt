package app.smallthings.email.feature.account.settings.impl.domain.usecase

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.profile.AccountProfile
import app.smallthings.email.feature.account.profile.AccountProfileRepository
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract.AccountSettingError
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract.UseCase

internal class GetAccountProfile(
    private val repository: AccountProfileRepository,
) : UseCase.GetAccountProfile {
    override fun invoke(accountId: AccountId): Flow<Outcome<AccountProfile, AccountSettingError>> {
        return repository.getById(accountId).map { profile ->
            if (profile != null) {
                Outcome.Success(profile)
            } else {
                Outcome.failure(
                    AccountSettingError.NotFound(
                        message = "AccountProfile not found for accountId: $accountId",
                    ),
                )
            }
        }
    }
}
