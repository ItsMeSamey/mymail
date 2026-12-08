package app.smallthings.email.compat.feature.account.setup.ui.options.display

import androidx.lifecycle.viewModelScope
import app.smallthings.email.compat.feature.account.common.domain.AccountDomainContract
import app.smallthings.email.compat.feature.account.setup.AccountSetupExternalContract
import app.smallthings.email.compat.feature.account.setup.ui.options.display.DisplayOptionsContract.Effect
import app.smallthings.email.compat.feature.account.setup.ui.options.display.DisplayOptionsContract.Event
import app.smallthings.email.compat.feature.account.setup.ui.options.display.DisplayOptionsContract.State
import app.smallthings.email.compat.feature.account.setup.ui.options.display.DisplayOptionsContract.Validator
import app.smallthings.email.compat.feature.account.setup.ui.options.display.DisplayOptionsContract.ViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.ui.contract.mvi.BaseViewModel
import app.smallthings.email.core.validation.input.StringInputField

internal class DisplayOptionsViewModel(
    private val validator: Validator,
    private val accountStateRepository: AccountDomainContract.AccountStateRepository,
    private val accountOwnerNameProvider: AccountSetupExternalContract.AccountOwnerNameProvider,
    initialState: State? = null,
) : BaseViewModel<State, Event, Effect>(
    initialState = initialState ?: accountStateRepository.getState().toDisplayOptionsState(),
    durableEffects = true,
),
    ViewModel {

    private var maySuggestName = true

    override fun event(event: Event) {
        when (event) {
            Event.LoadAccountState -> handleOneTimeEvent(event, ::loadAccountState)

            is Event.OnAccountNameChanged -> updateState { state ->
                state.copy(
                    accountName = state.accountName.updateValue(event.accountName),
                )
            }

            is Event.OnDisplayNameChanged -> {
                maySuggestName = false
                updateState { it.copy(displayName = it.displayName.updateValue(event.displayName)) }
            }

            is Event.OnEmailSignatureChanged -> updateState {
                it.copy(
                    emailSignature = it.emailSignature.updateValue(event.emailSignature),
                )
            }

            Event.OnNextClicked -> submit()

            Event.OnBackClicked -> navigateBack()
        }
    }

    private fun loadAccountState() {
        val field = state.value.displayName
        if (!maySuggestName || field.value.isNotEmpty() || field.error != null || field.isValid) return
        viewModelScope.launch {
            val ownerName = try {
                accountOwnerNameProvider.getOwnerName()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // The default account is optional. Manual entry must stay usable.
                return@launch
            }
            if (!ownerName.isNullOrBlank() && maySuggestName) {
                updateState {
                    if (it.displayName === field) it.copy(displayName = field.updateValue(ownerName)) else it
                }
            }
        }
    }

    private fun submit() = with(state.value) {
        val accountNameResult = validator.validateAccountName(accountName.value)
        val displayNameResult = validator.validateDisplayName(displayName.value)
        val emailSignatureResult = validator.validateEmailSignature(emailSignature.value)

        val hasError = listOf(
            accountNameResult,
            displayNameResult,
            emailSignatureResult,
        ).any { it is Outcome.Failure }

        updateState {
            it.copy(
                accountName = it.accountName.updateFromValidationOutcome(accountNameResult),
                displayName = it.displayName.updateFromValidationOutcome(displayNameResult),
                emailSignature = it.emailSignature.updateFromValidationOutcome(emailSignatureResult),
            )
        }

        if (!hasError) {
            accountStateRepository.setDisplayOptions(state.value.toAccountDisplayOptions())
            maySuggestName = false
            emitEffect(Effect.NavigateNext)
        }
    }

    private fun navigateBack() {
        maySuggestName = false
        emitEffect(Effect.NavigateBack)
    }
}
