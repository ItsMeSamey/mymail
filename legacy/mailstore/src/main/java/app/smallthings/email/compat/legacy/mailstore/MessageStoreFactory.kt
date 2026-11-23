package app.smallthings.email.compat.legacy.mailstore

import app.smallthings.email.feature.account.AccountId

interface MessageStoreFactory {
    fun create(accountId: AccountId): ListenableMessageStore
}
