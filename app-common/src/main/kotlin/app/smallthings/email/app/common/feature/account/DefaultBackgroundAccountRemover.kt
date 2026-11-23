package app.smallthings.email.app.common.feature.account

import android.content.Context
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.settings.api.BackgroundAccountRemover

/**
 * Triggers asynchronous removal of an account.
 */
class DefaultBackgroundAccountRemover(
    private val context: Context,
    private val accountManager: LegacyAccountManager,
) : BackgroundAccountRemover {
    override fun removeAccountAsync(accountId: AccountId) {
        val account = accountManager.findById(accountId) ?: return
        if (account.isFinishedSetup) {
            accountManager.updateSync(accountId) { it.copy(isFinishedSetup = false) }
        }

        AccountRemoverWorker.enqueueRemoveAccountWorker(context, accountId)
    }
}
