package app.smallthings.email.compat.feature.account.edit.ui.server.settings.save

import app.smallthings.email.compat.feature.account.edit.domain.AccountEditDomainContract.UseCase
import app.smallthings.email.compat.feature.account.edit.ui.server.settings.save.SaveServerSettingsContract.State
import app.smallthings.email.feature.account.AccountId

class SaveOutgoingServerSettingsViewModel(
    accountId: AccountId,
    saveServerSettings: UseCase.SaveServerSettings,
    initialState: State = State(),
) : BaseSaveServerSettingsViewModel(
    accountId = accountId,
    isIncoming = false,
    saveServerSettings = saveServerSettings,
    initialState = initialState,
)
