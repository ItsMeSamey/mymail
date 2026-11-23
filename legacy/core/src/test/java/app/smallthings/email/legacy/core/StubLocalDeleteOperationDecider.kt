package app.smallthings.email.legacy.core

import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.message.list.LocalDeleteOperationDecider

/**
 * A [LocalDeleteOperationDecider] that always returns false.
 */
class StubLocalDeleteOperationDecider : LocalDeleteOperationDecider {
    override fun isDeleteImmediately(
        accountId: AccountId,
        folderId: Long,
    ): Boolean = false
}
