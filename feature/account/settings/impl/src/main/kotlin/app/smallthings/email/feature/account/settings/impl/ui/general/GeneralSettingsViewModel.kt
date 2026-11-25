package app.smallthings.email.feature.account.settings.impl.ui.general

import androidx.lifecycle.viewModelScope
import com.eygraber.uri.Uri
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import net.thunderbird.components.core.logging.Logger
import net.thunderbird.components.core.outcome.handle
import app.smallthings.email.core.ui.contract.mvi.BaseViewModel
import app.smallthings.email.core.validation.input.IntegerInputField
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract.AccountSettingError
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract.UpdateGeneralSettingCommand
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract.UseCase
import app.smallthings.email.feature.account.settings.impl.ui.general.GeneralSettingsContract.Effect
import app.smallthings.email.feature.account.settings.impl.ui.general.GeneralSettingsContract.Event
import app.smallthings.email.feature.account.settings.impl.ui.general.GeneralSettingsContract.State

private const val TAG = "GeneralSettingsViewModel"

@Suppress("TooManyFunctions")
internal class GeneralSettingsViewModel(
    private val accountId: AccountId,
    private val getAccountName: UseCase.GetAccountName,
    private val getAccountProfile: UseCase.GetAccountProfile,
    private val updateGeneralSettings: UseCase.UpdateGeneralSettings,
    private val updateAvatarImage: UseCase.UpdateAvatarImage,
    private val logger: Logger,
    initialState: State = State(),
) : BaseViewModel<State, Event, Effect>(initialState, durableEffects = true), GeneralSettingsContract.ViewModel {

    init {
        observeAccountName()
        observeGeneralSettings()
    }

    override fun event(event: Event) {
        when (event) {
            is Event.OnBackPressed -> emitEffect(Effect.NavigateBack)
            is Event.OnAvatarChange -> updateSetting(UpdateGeneralSettingCommand.UpdateAvatar(event.avatar))
            is Event.OnColorChange -> updateSetting(UpdateGeneralSettingCommand.UpdateColor(event.color))
            is Event.OnNameChange -> updateSetting(UpdateGeneralSettingCommand.UpdateName(event.name))
            is Event.OnSelectAvatarImageClick -> emitEffect(Effect.OpenAvatarImagePicker)
            is Event.OnAvatarImagePicked -> saveAvatarImage(event.uri)
        }
    }

    fun saveAvatarEditorChange(event: Event, onComplete: (Boolean) -> Unit) {
        when (event) {
            is Event.OnColorChange -> updateSetting(UpdateGeneralSettingCommand.UpdateColor(event.color), onComplete)
            is Event.OnAvatarChange -> updateSetting(UpdateGeneralSettingCommand.UpdateAvatar(event.avatar), onComplete)
            is Event.OnAvatarImagePicked -> saveAvatarImage(event.uri, onComplete)
            else -> error("Unsupported avatar editor action")
        }
    }

    private fun saveAvatarImage(uri: Uri, onComplete: (Boolean) -> Unit = {}) {
        viewModelScope.launch {
            updateAvatarImage(accountId, uri).handle(
                onSuccess = { onComplete(true) },
                onFailure = {
                    handleError(it)
                    onComplete(false)
                },
            )
        }
    }

    private fun observeAccountName() {
        getAccountName(accountId)
            .onEach { outcome ->
                outcome.handle(
                    onSuccess = { updateState { state -> state.copy(subtitle = it) } },
                    onFailure = { handleError(it) },
                )
            }.launchIn(viewModelScope)
    }

    private fun observeGeneralSettings() {
        getAccountProfile(accountId)
            .onEach { outcome ->
                outcome.handle(
                    onSuccess = { profile ->
                        updateState { state ->
                            state.copy(
                                name = state.name.updateValue(profile.name),
                                color = IntegerInputField(value = profile.color),
                                avatar = profile.avatar,
                            )
                        }
                    },
                    onFailure = {
                        updateState { state -> state.copy(avatar = null) }
                        handleError(it)
                    },
                )
            }.launchIn(viewModelScope)
    }

    private fun updateSetting(command: UpdateGeneralSettingCommand, onComplete: (Boolean) -> Unit = {}) {
        viewModelScope.launch {
            updateGeneralSettings(accountId, command).handle(
                onSuccess = { onComplete(true) },
                onFailure = {
                    handleError(it)
                    onComplete(false)
                },
            )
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
