package app.smallthings.email.app.common.account.data

import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.feature.account.AccountId

internal interface AccountFolderUpdater {
    fun resetVisibleLimits(accountId: AccountId, visibleLimit: Int)
}

private const val TAG = "LegacyAccountFolderUpdater"

internal class LegacyAccountFolderUpdater(
    private val localStoreProvider: LocalStoreProvider,
    private val logger: Logger,
) : AccountFolderUpdater {
    override fun resetVisibleLimits(accountId: AccountId, visibleLimit: Int) {
        try {
            localStoreProvider.getInstance(accountId).resetVisibleLimits(visibleLimit)
        } catch (e: MessagingException) {
            logger.error(tag = TAG, throwable = e) { "Failed to reset folder visible limits" }
        }
    }
}
