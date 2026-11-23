package app.smallthings.email.compat.feature.account.setup.ui.options.sync

import app.smallthings.email.compat.feature.account.common.domain.AccountDomainContract
import app.smallthings.email.compat.feature.account.setup.ui.options.sync.SyncOptionsContract.Effect
import app.smallthings.email.compat.feature.account.setup.ui.options.sync.SyncOptionsContract.Event
import app.smallthings.email.compat.feature.account.setup.ui.options.sync.SyncOptionsContract.State
import app.smallthings.email.compat.feature.account.setup.ui.options.sync.SyncOptionsContract.ViewModel
import app.smallthings.email.core.ui.contract.mvi.BaseViewModel

internal class SyncOptionsViewModel(
    private val accountStateRepository: AccountDomainContract.AccountStateRepository,
    initialState: State? = null,
) : BaseViewModel<State, Event, Effect>(
    initialState = initialState ?: accountStateRepository.getState().toSyncOptionsState(),
    durableEffects = true,
),
    ViewModel {

    override fun event(event: Event) {
        when (event) {
            Event.LoadAccountState -> handleOneTimeEvent(event, ::loadAccountState)

            is Event.OnCheckFrequencyChanged -> updateState {
                it.copy(
                    checkFrequency = event.checkFrequency,
                )
            }

            is Event.OnMessageDisplayCountChanged -> updateState { state ->
                state.copy(
                    messageDisplayCount = event.messageDisplayCount,
                )
            }

            is Event.OnShowNotificationChanged -> updateState { state ->
                state.copy(
                    showNotification = event.showNotification,
                )
            }

            Event.OnNextClicked -> submit()

            Event.OnBackClicked -> navigateBack()
        }
    }

    private fun loadAccountState() {
        updateState {
            accountStateRepository.getState().toSyncOptionsState()
        }
    }

    private fun submit() {
        accountStateRepository.setSyncOptions(state.value.toAccountSyncOptions())
        navigateNext()
    }

    private fun navigateBack() = emitEffect(Effect.NavigateBack)

    private fun navigateNext() = emitEffect(Effect.NavigateNext)
}
