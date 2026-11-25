package app.smallthings.email.compat.feature.account.setup.ui.specialfolders

import androidx.lifecycle.viewModelScope
import app.smallthings.email.compat.feature.account.common.domain.AccountDomainContract
import app.smallthings.email.compat.feature.account.common.domain.AccountDomainContract.ServerOperation
import app.smallthings.email.compat.feature.account.common.domain.entity.AccountState
import app.smallthings.email.compat.feature.account.common.domain.entity.SpecialFolderOptions
import app.smallthings.email.compat.feature.account.common.domain.entity.SpecialFolderSettings
import app.smallthings.email.compat.feature.account.common.ui.WizardConstants
import app.smallthings.email.compat.feature.account.setup.domain.DomainContract.UseCase
import app.smallthings.email.compat.feature.account.setup.ui.specialfolders.SpecialFoldersContract.Effect
import app.smallthings.email.compat.feature.account.setup.ui.specialfolders.SpecialFoldersContract.Event
import app.smallthings.email.compat.feature.account.setup.ui.specialfolders.SpecialFoldersContract.FormEvent
import app.smallthings.email.compat.feature.account.setup.ui.specialfolders.SpecialFoldersContract.State
import app.smallthings.email.compat.feature.account.setup.ui.specialfolders.SpecialFoldersContract.ViewModel
import app.smallthings.email.legacy.mail.folders.FolderFetcherException
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.ui.contract.mvi.BaseViewModel
import app.smallthings.email.legacy.logging.Log

private const val TAG = "SpecialFoldersViewModel"

class SpecialFoldersViewModel(
    private val formUiModel: SpecialFoldersContract.FormUiModel,
    private val getSpecialFolderOptions: UseCase.GetSpecialFolderOptions,
    private val validateSpecialFolderOptions: UseCase.ValidateSpecialFolderOptions,
    private val accountStateRepository: AccountDomainContract.AccountStateRepository,
    initialState: State = State(),
) : BaseViewModel<State, Event, Effect>(initialState, durableEffects = true),
    ViewModel {
    private var loadedOperation: ServerOperation? = null
    private var pendingNavigation: Pair<Effect.NavigateNext, ServerOperation>? = null

    override suspend fun collectEffects(onEffect: (Effect) -> Unit) {
        super<BaseViewModel>.collectEffects consume@{ effect ->
            if (effect is Effect.NavigateNext) {
                val pending = pendingNavigation?.takeIf { it.first === effect } ?: return@consume
                pendingNavigation = null
                if (pending.second.isCurrent()) onEffect(effect) else showSupersededLoad()
            } else {
                onEffect(effect)
            }
        }
    }

    override fun event(event: Event) {
        when (event) {
            Event.LoadSpecialFolderOptions -> handleOneTimeEvent(event, ::onLoadSpecialFolderOptions)
            is FormEvent -> onFormEvent(event)
            Event.OnNextClicked -> onNextClicked()
            Event.OnBackClicked -> onBackClicked()
            Event.OnRetryClicked -> onRetryClicked()
        }
    }

    private fun onFormEvent(event: FormEvent) {
        updateState {
            it.copy(
                formState = formUiModel.event(event, it.formState),
            )
        }
    }

    private fun onLoadSpecialFolderOptions() {
        val account = accountStateRepository.getState()
        val operation = accountStateRepository.bindServerOperation(account) ?: return showSupersededLoad()
        viewModelScope.launch {
            val specialFolderOptions = loadSpecialFolderOptions(account, operation) ?: return@launch
            currentCoroutineContext().ensureActive()
            if (!operation.isCurrent()) {
                showSupersededLoad()
                return@launch
            }
            loadedOperation = operation

            updateState { state ->
                state.copy(
                    formState = specialFolderOptions.toFormState(),
                )
            }

            val result = validateSpecialFolderOptions(specialFolderOptions)
            when (result) {
                is Outcome.Failure -> {
                    updateState {
                        it.copy(
                            isManualSetup = true,
                            isSuccess = false,
                            isLoading = false,
                        )
                    }
                }

                is Outcome.Success<Unit> -> {
                    updateState {
                        it.copy(
                            isSuccess = true,
                        )
                    }

                    if (!saveSpecialFolderSettings()) return@launch

                    delay(WizardConstants.CONTINUE_NEXT_DELAY)
                    navigateNext()
                }
            }
        }
    }

    private suspend fun loadSpecialFolderOptions(
        accountState: AccountState,
        operation: ServerOperation,
    ): SpecialFolderOptions? {
        return try {
            getSpecialFolderOptions.loadFor(accountState, operation)
        } catch (exception: FolderFetcherException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Could not load special folders")
            updateState { state ->
                state.copy(
                    isLoading = false,
                    isSuccess = false,
                    error = SpecialFoldersContract.Failure.LoadFoldersFailed(exception.messageFromServer),
                )
            }
            null
        }
    }

    private fun saveSpecialFolderSettings(): Boolean {
        val formState = state.value.formState
        val settings = SpecialFolderSettings(
            archiveSpecialFolderOption = formState.selectedArchiveSpecialFolderOption,
            draftsSpecialFolderOption = formState.selectedDraftsSpecialFolderOption,
            sentSpecialFolderOption = formState.selectedSentSpecialFolderOption,
            spamSpecialFolderOption = formState.selectedSpamSpecialFolderOption,
            trashSpecialFolderOption = formState.selectedTrashSpecialFolderOption,
        )
        if (loadedOperation?.commitSpecialFolderSettings(settings) != true) {
            showSupersededLoad()
            return false
        }
        updateState { it.copy(isLoading = false) }
        return true
    }

    private fun showSupersededLoad() {
        loadedOperation = null
        updateState { State(isLoading = false, error = SpecialFoldersContract.Failure.LoadFoldersFailed(null)) }
    }

    private fun onNextClicked() {
        if (saveSpecialFolderSettings()) navigateNext()
    }

    private fun navigateNext() {
        val operation = loadedOperation?.takeIf { it.isCurrent() } ?: return showSupersededLoad()
        if (pendingNavigation != null) return
        val effect = Effect.NavigateNext(isManualSetup = state.value.isManualSetup)
        pendingNavigation = effect to operation
        viewModelScope.coroutineContext.cancelChildren()
        emitEffect(effect)
    }

    private fun onBackClicked() {
        pendingNavigation = null
        loadedOperation = null
        viewModelScope.coroutineContext.cancelChildren()
        emitEffect(Effect.NavigateBack)
    }

    private fun onRetryClicked() {
        pendingNavigation = null
        loadedOperation = null
        viewModelScope.coroutineContext.cancelChildren()
        updateState {
            it.copy(
                isLoading = true,
                error = null,
            )
        }
        onLoadSpecialFolderOptions()
    }
}
