package app.smallthings.email.legacy.mailstore

import app.smallthings.email.feature.account.AccountId

interface StorageFilesProviderFactory {
    fun createStorageFilesProvider(accountId: AccountId): StorageFilesProvider
}
