package app.smallthings.email.feature.mail.message.list.internal

import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.message.list.LocalDeleteOperationDecider
import app.smallthings.email.feature.mail.message.list.deletesImmediatelyFrom

internal class DefaultLocalDeleteOperationDecider(
    private val accountManager: LegacyAccountManager,
) : LocalDeleteOperationDecider {
    override fun isDeleteImmediately(
        accountId: AccountId,
        folderId: Long,
    ): Boolean {
        val account = accountManager.findById(accountId) ?: error("Account not found $accountId")

        return account.deletesImmediatelyFrom(folderId)
    }
}
