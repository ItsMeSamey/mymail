package app.smallthings.email.legacy.core

import app.smallthings.email.core.android.account.AccountDefaultsProvider
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.preference.storage.Storage
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.message.list.LocalDeleteOperationDecider

class FakeAccountDefaultsProvider : AccountDefaultsProvider {
    override fun applyDefaults(account: LegacyAccount): LegacyAccount {
        return account.copy(
            identities = listOf(
                Identity(
                    signatureUse = false,
                    signature = null,
                    description = "Fake identity",
                ),
            ),
        )
    }

    override fun applyOverwrites(account: LegacyAccount, storage: Storage): LegacyAccount {
        return account
    }
}

/**
 * A [LocalDeleteOperationDecider] that always returns false.
 */
class StubLocalDeleteOperationDecider : LocalDeleteOperationDecider {
    override fun isDeleteImmediately(
        accountId: AccountId,
        folderId: Long,
    ): Boolean = false
}
