package app.smallthings.email.compat.feature.account.setup.ui.options.display

import android.content.Context
import android.text.InputType
import android.view.View
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.viewModelScope
import app.smallthings.email.android.R
import app.smallthings.email.compat.feature.account.common.domain.AccountDomainContract
import app.smallthings.email.compat.feature.account.setup.AccountSetupExternalContract
import app.smallthings.email.compat.feature.account.setup.domain.usecase.ValidateAccountName
import app.smallthings.email.compat.feature.account.setup.domain.usecase.ValidateDisplayName
import app.smallthings.email.compat.feature.account.setup.domain.usecase.ValidateEmailSignature
import app.smallthings.email.compat.feature.account.setup.ui.NativeSetupScreen
import app.smallthings.email.compat.feature.account.setup.ui.observeSetup
import app.smallthings.email.compat.feature.account.setup.ui.options.display.DisplayOptionsContract.Effect
import app.smallthings.email.compat.feature.account.setup.ui.options.display.DisplayOptionsContract.Event
import app.smallthings.email.compat.feature.account.setup.ui.options.display.DisplayOptionsContract.State
import app.smallthings.email.compat.feature.account.setup.ui.options.display.DisplayOptionsContract.Validator
import app.smallthings.email.compat.feature.account.setup.ui.options.display.DisplayOptionsContract.ViewModel
import app.smallthings.email.compat.feature.account.setup.ui.setupBack
import app.smallthings.email.core.common.provider.BrandNameProvider
import app.smallthings.email.core.ui.contract.mvi.BaseViewModel
import app.smallthings.email.core.validation.ValidationOutcome
import app.smallthings.email.core.validation.input.StringInputField
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import net.thunderbird.components.core.outcome.Outcome

internal fun DisplayOptionsScreen(
    context: Context,
    lifecycleOwner: LifecycleOwner,
    onNext: () -> Unit,
    onBack: () -> Unit,
    viewModel: ViewModel,
    brandNameProvider: BrandNameProvider,
): View {
    val screen = NativeSetupScreen(context, brandNameProvider.brandName,
        onBack = { viewModel.event(Event.OnBackClicked) },
        onNext = { viewModel.event(Event.OnNextClicked) }, scrollHeader = true)
    screen.section(context.getString(R.string.account_setup_options_section_display_options))
    val accountName = screen.field(context.getString(R.string.account_setup_options_account_name_label)) {
        viewModel.event(Event.OnAccountNameChanged(it))
    }
    val displayName = screen.field(context.getString(R.string.account_setup_options_your_name_label),
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PERSON_NAME) {
        viewModel.event(Event.OnDisplayNameChanged(it))
    }
    val signature = screen.field(context.getString(R.string.account_setup_options_email_signature_label),
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE, multiline = true) {
        viewModel.event(Event.OnEmailSignatureChanged(it))
    }
    screen.setupBack(lifecycleOwner) { viewModel.event(Event.OnBackClicked) }
    screen.retireWith(lifecycleOwner)
    screen.observeSetup(lifecycleOwner, viewModel, effect = {
        when (it) {
            Effect.NavigateBack -> onBack()
            Effect.NavigateNext -> onNext()
        }
    }, render = {
        accountName.bind(it.accountName.value, it.accountName.error?.toResourceString(context.resources))
        displayName.bind(it.displayName.value, it.displayName.error?.toResourceString(context.resources))
        signature.bind(it.emailSignature.value, it.emailSignature.error?.toResourceString(context.resources))
    }, initialize = { viewModel.event(Event.LoadAccountState) })
    return screen
}

internal class DisplayOptionsValidator(
    private val accountNameValidator: ValidateAccountName = ValidateAccountName(),
    private val displayNameValidator: ValidateDisplayName = ValidateDisplayName(),
    private val emailSignatureValidator: ValidateEmailSignature = ValidateEmailSignature(),
) : Validator {
    override fun validateAccountName(accountName: String): ValidationOutcome {
        return accountNameValidator.execute(accountName)
    }

    override fun validateDisplayName(displayName: String): ValidationOutcome {
        return displayNameValidator.execute(displayName)
    }

    override fun validateEmailSignature(emailSignature: String): ValidationOutcome {
        return emailSignatureValidator.execute(emailSignature)
    }
}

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
