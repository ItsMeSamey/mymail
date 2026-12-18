package app.smallthings.email.compat.feature.account.setup.ui.options.sync

import app.smallthings.email.compat.feature.account.common.domain.AccountDomainContract
import app.smallthings.email.compat.feature.account.setup.ui.options.sync.SyncOptionsContract.Effect
import app.smallthings.email.compat.feature.account.setup.ui.options.sync.SyncOptionsContract.Event
import app.smallthings.email.compat.feature.account.common.domain.entity.AccountSyncOptions
import app.smallthings.email.compat.feature.account.setup.ui.options.sync.SyncOptionsContract.ViewModel
import app.smallthings.email.core.ui.contract.mvi.BaseViewModel

internal class SyncOptionsViewModel(
    private val accountStateRepository: AccountDomainContract.AccountStateRepository,
    override val intervals: List<Int>,
) : BaseViewModel<AccountSyncOptions, Event, Effect>(
    initialState = accountStateRepository.getState().syncOptions?.let {
        if (it.checkFrequencyInMinutes in intervals) it else it.copy(checkFrequencyInMinutes = AccountSyncOptions.DEFAULT_CHECK_MINUTES)
    } ?: AccountSyncOptions(),
    durableEffects = true,
),
    ViewModel {

    override fun event(event: Event) {
        when (event) {
            is Event.OnCheckFrequencyChanged -> if (event.minutes in intervals) {
                updateState { it.copy(checkFrequencyInMinutes = event.minutes) }
            }

            is Event.OnShowNotificationChanged -> updateState { state ->
                state.copy(
                    showNotification = event.showNotification,
                )
            }

            Event.OnNextClicked -> {
                accountStateRepository.setSyncOptions(state.value)
                emitEffect(Effect.NavigateNext)
            }

            Event.OnBackClicked -> emitEffect(Effect.NavigateBack)
        }
    }
}
