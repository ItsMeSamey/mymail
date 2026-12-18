package app.smallthings.email.app.common.feature.account

import android.content.Context
import java.util.UUID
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
        val account = accountManager.updateSync(accountId) {
            if (it.isFinishedSetup || it.removalId == null) {
                it.copy(isFinishedSetup = false, removalId = UUID.randomUUID().toString())
            } else {
                it
            }
        } ?: return
        resumeAccountRemovalAsync(accountId, account.removalId)
    }

    override fun resumeAccountRemovalAsync(accountId: AccountId, removalId: String?) {
        AccountRemoverWorker.enqueueRemoveAccountWorker(context, accountId, removalId)
    }
}
