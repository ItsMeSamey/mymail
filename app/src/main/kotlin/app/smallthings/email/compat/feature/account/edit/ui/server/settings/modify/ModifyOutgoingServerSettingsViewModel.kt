package app.smallthings.email.compat.feature.account.edit.ui.server.settings.modify

import app.smallthings.email.compat.feature.account.server.settings.ui.common.ServerSettingsLoadState
import kotlinx.coroutines.CancellationException
import androidx.lifecycle.viewModelScope
import app.smallthings.email.compat.feature.account.common.domain.AccountDomainContract
import app.smallthings.email.compat.feature.account.common.domain.entity.InteractionMode
import app.smallthings.email.compat.feature.account.edit.domain.AccountEditDomainContract
import app.smallthings.email.compat.feature.account.server.settings.ui.outgoing.OutgoingServerSettingsContract
import app.smallthings.email.compat.feature.account.server.settings.ui.outgoing.OutgoingServerSettingsViewModel
import app.smallthings.email.compat.feature.account.server.settings.ui.outgoing.toOutgoingServerSettingsState
import kotlinx.coroutines.launch
import app.smallthings.email.feature.account.AccountId

class ModifyOutgoingServerSettingsViewModel(
    val accountId: AccountId,
    private val accountStateLoader: AccountEditDomainContract.UseCase.LoadAccountState,
    validator: OutgoingServerSettingsContract.Validator,
    accountStateRepository: AccountDomainContract.AccountStateRepository,
    initialState: OutgoingServerSettingsContract.State = OutgoingServerSettingsContract.State(),
) : OutgoingServerSettingsViewModel(
    mode = InteractionMode.Edit,
    validator = validator,
    accountStateRepository = accountStateRepository,
    initialState = initialState.copy(loadState = ServerSettingsLoadState.Loading),
) {
    override fun loadAccountState() {
        updateState { it.copy(loadState = ServerSettingsLoadState.Loading) }
        viewModelScope.launch {
            try {
                val account = accountStateLoader.execute(accountId)
                updateState { account.toOutgoingServerSettingsState() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                updateState { it.copy(loadState = ServerSettingsLoadState.Failed) }
            }
        }
    }
}
