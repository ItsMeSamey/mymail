package app.smallthings.email.compat.feature.account.edit.ui.server.settings.modify

import androidx.lifecycle.viewModelScope
import app.smallthings.email.compat.feature.account.common.domain.AccountDomainContract
import app.smallthings.email.compat.feature.account.common.domain.entity.InteractionMode
import app.smallthings.email.compat.feature.account.edit.domain.AccountEditDomainContract
import app.smallthings.email.compat.feature.account.server.settings.ui.common.ServerSettingsLoadState
import app.smallthings.email.compat.feature.account.server.settings.ui.incoming.IncomingServerSettingsContract
import app.smallthings.email.compat.feature.account.server.settings.ui.incoming.IncomingServerSettingsViewModel
import app.smallthings.email.compat.feature.account.server.settings.ui.incoming.offeredClientProfiles
import app.smallthings.email.compat.feature.account.server.settings.ui.incoming.toIncomingServerSettingsState
import app.smallthings.email.compat.feature.account.server.settings.ui.outgoing.OutgoingServerSettingsContract
import app.smallthings.email.compat.feature.account.server.settings.ui.outgoing.OutgoingServerSettingsViewModel
import app.smallthings.email.compat.feature.account.server.settings.ui.outgoing.toOutgoingServerSettingsState
import app.smallthings.email.feature.account.AccountId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class ModifyIncomingServerSettingsViewModel(
    val accountId: AccountId,
    private val accountStateLoader: AccountEditDomainContract.UseCase.LoadAccountState,
    accountStateRepository: AccountDomainContract.AccountStateRepository,
    initialState: IncomingServerSettingsContract.State = IncomingServerSettingsContract.State(),
) : IncomingServerSettingsViewModel(
    mode = InteractionMode.Edit,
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

class ModifyOutgoingServerSettingsViewModel(
    val accountId: AccountId,
    private val accountStateLoader: AccountEditDomainContract.UseCase.LoadAccountState,
    accountStateRepository: AccountDomainContract.AccountStateRepository,
    initialState: OutgoingServerSettingsContract.State = OutgoingServerSettingsContract.State(),
) : OutgoingServerSettingsViewModel(
    mode = InteractionMode.Edit,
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
