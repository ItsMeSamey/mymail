package app.smallthings.email.compat.legacy.mailstore

import app.smallthings.email.feature.account.AccountId

internal class FakeMessageStoreFactory(
    private val messageStoresById: Map<AccountId, ListenableMessageStore>,
) : MessageStoreFactory {
    override fun create(accountId: AccountId): ListenableMessageStore =
        messageStoresById[accountId] ?: error("Account not found: $accountId")
}
