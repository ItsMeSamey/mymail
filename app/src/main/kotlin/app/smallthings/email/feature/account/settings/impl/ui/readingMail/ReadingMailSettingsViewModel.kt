package app.smallthings.email.feature.account.settings.impl.ui.readingMail

import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import net.thunderbird.components.core.logging.Logger
import net.thunderbird.components.core.outcome.handle
import app.smallthings.email.core.android.account.ShowPictures
import app.smallthings.email.core.common.resources.StringsResourceManager
import app.smallthings.email.core.ui.contract.mvi.BaseViewModel
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.settings.impl.ui.AccountPageOptions
import app.smallthings.email.feature.account.settings.impl.ui.accountPageError
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract.AccountSettingError
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract.UseCase
import app.smallthings.email.feature.account.settings.impl.ui.readingMail.ReadingMailSettingsContract.Effect
import app.smallthings.email.feature.account.settings.impl.ui.readingMail.ReadingMailSettingsContract.Event
import app.smallthings.email.feature.account.settings.impl.ui.readingMail.ReadingMailSettingsContract.State

private const val TAG = "ReadingMailSettingsViewModel"
internal class ReadingMailSettingsViewModel(
    private val accountId: AccountId,
    private val getAccountName: UseCase.GetAccountName,
    private val getLegacyAccount: UseCase.GetLegacyAccount,
    private val updateReadMailSettings: UseCase.UpdateReadMailSettings,
    private val logger: Logger,
    private val resources: StringsResourceManager,
    initialState: State = State(
        showPictures = AccountPageOptions.reading.option(ShowPictures.NEVER.name, resources),
    ),
) : BaseViewModel<State, Event, Effect>(initialState, durableEffects = true), ReadingMailSettingsContract.ViewModel {
    override fun event(event: Event) {
        when (event) {
            is Event.OnBackPressed -> emitEffect(Effect.NavigateBack)

            is Event.OnShowPicturesChange -> {
                viewModelScope.launch {
                    updateReadMailSettings(
                        accountId = accountId,
                        command = AccountSettingsDomainContract.UpdateReadMessageSettingsCommand.UpdateShowPictures(
                            event.showPictures.id,
                        ),
                    ).handle(
                        onSuccess = {
                            updateState { state -> state.copy(showPictures = event.showPictures) }
                        },
                        onFailure = {
                            handleError(it)
                        },
                    )
                }
            }
        }
    }

    init {
        observeAccountName()
        observeReadingMailSettings()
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

    private fun observeReadingMailSettings() {
        viewModelScope.launch {
            getLegacyAccount(accountId).handle(
                onSuccess = {
                    val showPictures = AccountPageOptions.reading.option(it.showPictures.name, resources)

                    updateState { state -> state.copy(showPictures = showPictures) }
                },
                onFailure = {
                    handleError(it)
                },
            )
        }
    }

    private fun handleError(error: AccountSettingError) = logger.accountPageError(TAG, error)
}
