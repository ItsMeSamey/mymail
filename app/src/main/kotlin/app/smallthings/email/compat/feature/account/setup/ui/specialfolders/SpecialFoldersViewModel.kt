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
import app.smallthings.email.compat.feature.account.setup.ui.specialfolders.SpecialFoldersContract.Role
import app.smallthings.email.compat.feature.account.setup.ui.specialfolders.SpecialFoldersContract.State
import app.smallthings.email.compat.feature.account.setup.ui.specialfolders.SpecialFoldersContract.ViewModel
import app.smallthings.email.compat.feature.account.setup.ui.specialfolders.SpecialFoldersPolicy.Input
import app.smallthings.email.compat.feature.account.setup.ui.specialfolders.SpecialFoldersPolicy.flags
import app.smallthings.email.compat.feature.account.setup.ui.specialfolders.SpecialFoldersPolicy.publish
import app.smallthings.email.legacy.mail.folders.FolderFetcherException
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import app.smallthings.email.core.ui.contract.mvi.BaseViewModel
import app.smallthings.email.legacy.logging.Log

private const val TAG = "SpecialFoldersViewModel"

class SpecialFoldersViewModel(
    private val getSpecialFolderOptions: UseCase.GetSpecialFolderOptions,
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
            is FormEvent -> if (loadedOperation?.isCurrent() == true) {
                updateState { it.copy(formState = it.formState.select(event, it.flags)) }
            }
            Event.OnNextClicked -> if (saveSpecialFolderSettings()) navigateNext()
            Event.OnBackClicked -> {
                abandon()
                emitEffect(Effect.NavigateBack)
            }
            Event.OnRetryClicked -> {
                abandon()
                updateState { it.publish(SpecialFoldersPolicy.plan(Input.Retry, it.flags)) }
                onLoadSpecialFolderOptions()
            }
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

            val start = SpecialFoldersPolicy.plan(Input.Loaded, state.value.flags, specialFolderOptions.automaticSelectionComplete)
            updateState { it.copy(formState = SpecialFoldersContract.FormState(specialFolderOptions)).publish(start) }
            if (start and 16 != 0 && saveSpecialFolderSettings()) {
                delay(WizardConstants.CONTINUE_NEXT_DELAY)
                navigateNext()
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
            updateState {
                it.publish(SpecialFoldersPolicy.plan(Input.Failed, it.flags),
                    SpecialFoldersContract.Failure.LoadFoldersFailed(exception.messageFromServer))
            }
            null
        }
    }

    private fun saveSpecialFolderSettings(): Boolean {
        val formState = state.value.formState
        val settings = SpecialFolderSettings(
            formState[Role.Archive], formState[Role.Drafts], formState[Role.Sent], formState[Role.Spam], formState[Role.Trash],
        )
        if (loadedOperation?.commitSpecialFolderSettings(settings) != true) {
            showSupersededLoad()
            return false
        }
        updateState { it.publish(SpecialFoldersPolicy.plan(Input.Saved, it.flags)) }
        return true
    }

    private fun showSupersededLoad() {
        loadedOperation = null
        updateState { State(isLoading = false, error = SpecialFoldersContract.Failure.LoadFoldersFailed(null)) }
    }

    private fun navigateNext() {
        val operation = loadedOperation?.takeIf { it.isCurrent() } ?: return showSupersededLoad()
        if (pendingNavigation != null) return
        val effect = Effect.NavigateNext(isManualSetup = state.value.isManualSetup)
        pendingNavigation = effect to operation
        viewModelScope.coroutineContext.cancelChildren()
        emitEffect(effect)
    }

    private fun abandon() {
        pendingNavigation = null
        loadedOperation = null
        viewModelScope.coroutineContext.cancelChildren()
    }
}
