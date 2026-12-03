package app.smallthings.email.compat.feature.account.edit.ui.server.settings.modify

import app.smallthings.email.compat.feature.account.server.settings.ui.common.ServerSettingsLoadState
import app.smallthings.email.compat.feature.account.server.settings.ui.incoming.offeredClientProfiles
import kotlinx.coroutines.CancellationException
import androidx.lifecycle.viewModelScope
import app.smallthings.email.compat.feature.account.common.domain.AccountDomainContract
import app.smallthings.email.compat.feature.account.common.domain.entity.InteractionMode
import app.smallthings.email.compat.feature.account.edit.domain.AccountEditDomainContract
import app.smallthings.email.compat.feature.account.server.settings.ui.incoming.IncomingServerSettingsContract
import app.smallthings.email.compat.feature.account.server.settings.ui.incoming.IncomingServerSettingsViewModel
import app.smallthings.email.compat.feature.account.server.settings.ui.incoming.toIncomingServerSettingsState
import kotlinx.coroutines.launch
import app.smallthings.email.feature.account.AccountId

class ModifyIncomingServerSettingsViewModel(
    val accountId: AccountId,
    private val accountStateLoader: AccountEditDomainContract.UseCase.LoadAccountState,
    validator: IncomingServerSettingsContract.Validator,
    accountStateRepository: AccountDomainContract.AccountStateRepository,
    initialState: IncomingServerSettingsContract.State = IncomingServerSettingsContract.State(),
) : IncomingServerSettingsViewModel(
    mode = InteractionMode.Edit,
    validator = validator,
    accountStateRepository = accountStateRepository,
    initialState = initialState.copy(loadState = ServerSettingsLoadState.Loading),
) {

    internal var initialClientProfile: String? = null

    override fun loadAccountState() {
        updateState { it.copy(loadState = ServerSettingsLoadState.Loading) }
        viewModelScope.launch {
            try {
                val account = accountStateLoader.execute(accountId)
                val loaded = account.toIncomingServerSettingsState()
                val requested = initialClientProfile
                val next = if (requested != null && requested in offeredClientProfiles(loaded.server.value)) {
                    loaded.copy(imapClientIdPresetKey = requested)
                } else loaded
                updateState { next }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                updateState { it.copy(loadState = ServerSettingsLoadState.Failed) }
            }
        }
    }
}
