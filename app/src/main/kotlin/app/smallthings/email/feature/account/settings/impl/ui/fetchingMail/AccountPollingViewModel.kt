package app.smallthings.email.feature.account.settings.impl.ui.fetchingMail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import net.thunderbird.components.core.logging.Logger
import net.thunderbird.components.core.outcome.handle
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract.AccountSettingError
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract.UpdateFetchingMailSettingsCommand.UpdateFolderPollFrequency
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract.UseCase

private const val TAG = "AccountPollingViewModel"

internal class AccountPollingViewModel(
    private val accountId: AccountId,
    private val logger: Logger,
    private val updateFetchingMailSettings: UseCase.UpdateFetchingMailSettings,
    private val pollingReconciliation: UseCase.PollingReconciliation,
) : ViewModel() {
    val pendingPollFrequency = pollingReconciliation.observePendingFrequency(accountId)
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    fun select(minutes: Int) {
        viewModelScope.launch {
            updateFetchingMailSettings(accountId, UpdateFolderPollFrequency(minutes))
                .handle(onSuccess = {}, onFailure = ::handleError)
        }
    }

    fun retry() {
        viewModelScope.launch {
            pollingReconciliation.retry(accountId).handle(onSuccess = {}, onFailure = ::handleError)
        }
    }

    private fun handleError(error: AccountSettingError) {
        when (error) {
            is AccountSettingError.NotFound -> logger.error(tag = TAG, message = { error.message })
            is AccountSettingError.StorageError -> logger.error(tag = TAG, message = { error.message })
            is AccountSettingError.UnsupportedFormat -> logger.error(tag = TAG, message = { error.message })
            is AccountSettingError.UnsupportedMessageFormat -> logger.error(tag = TAG, message = { error.message })
            is AccountSettingError.UnsupportedQuoteStyle -> logger.error(tag = TAG, message = { error.message })
        }
    }
}
