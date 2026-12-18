package app.smallthings.email.compat.feature.account.edit.ui.server.settings

import app.smallthings.email.compat.feature.account.common.domain.entity.AccountState
import app.smallthings.email.compat.feature.account.edit.AccountEditExternalContract.AccountServerSettingsUpdater
import app.smallthings.email.compat.feature.account.edit.AccountEditExternalContract.AccountUpdaterFailure
import app.smallthings.email.feature.account.AccountId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Opens the validation page only after the current incoming edit is known to target its original mailbox. */
internal suspend fun <T> createIncomingMailboxValidationPage(
    accountId: AccountId,
    getStagedState: () -> AccountState,
    updater: AccountServerSettingsUpdater,
    renderFailure: (AccountUpdaterFailure) -> T,
    renderValidation: (AccountState) -> T,
): T {
    val staged = getStagedState()
    val settings = staged.incomingServerSettings
    if (staged.id != accountId || settings == null) {
        return renderFailure(AccountUpdaterFailure.AccountNotFound(accountId))
    }

    val snapshot = settings.copy(extra = settings.extra.toMap())
    val failure = try {
        updater.checkIncomingMailboxScope(accountId, snapshot)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        AccountUpdaterFailure.UnknownError(e)
    }
    currentCoroutineContext().ensureActive()
    val current = getStagedState()
    if (current.id != accountId || current.incomingServerSettings != snapshot || current.emailAddress != staged.emailAddress) {
        val error = IllegalStateException("Incoming settings changed during preflight")
        return renderFailure(AccountUpdaterFailure.UnknownError(error))
    }

    if (failure != null) return renderFailure(failure)
    val checked = AccountState(
        id = accountId,
        emailAddress = staged.emailAddress,
        incomingServerSettings = snapshot,
    )
    return renderValidation(checked)
}
