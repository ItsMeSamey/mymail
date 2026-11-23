package app.smallthings.email.feature.account.settings.impl.domain.usecase

import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountRepository
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract.UpdateSearchSettingsCommand
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract.UseCase

internal class UpdateSearchSettings(
    private val repository: LegacyAccountRepository,
) : UseCase.UpdateSearchSettings {
    override suspend fun invoke(
        accountId: AccountId,
        command: UpdateSearchSettingsCommand,
    ): Outcome<Unit, AccountSettingsDomainContract.AccountSettingError> {
        return repository.update(accountId) { account: LegacyAccount ->
            when (command) {
                is UpdateSearchSettingsCommand.UpdateServerSearchLimit -> {
                    account.copy(remoteSearchNumResults = command.value)
                }
            }
        }
            ?.let { Outcome.success(Unit) }
            ?: Outcome.failure(AccountSettingsDomainContract.AccountSettingError.NotFound("Account not found"))
    }
}
