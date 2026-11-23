package app.smallthings.email.legacy.controller

import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.feature.account.AccountCapabilities
import app.smallthings.email.feature.account.AccountId

class RealAccountCapabilities(
    private val messagingController: MessagingController,
    private val accountManager: LegacyAccountManager,
): AccountCapabilities {
    override fun supportsUpload(accountId: AccountId): Boolean {
       val account = accountManager.findById(accountId) ?: return false
       return messagingController.supportsUpload(account.id)
    }
}
