package app.smallthings.email.legacy.mailstore

import android.content.Context
import app.smallthings.email.feature.account.AccountId

class AndroidStorageFilesProviderFactory(
    private val context: Context,
) : StorageFilesProviderFactory {
    override fun createStorageFilesProvider(accountId: AccountId): StorageFilesProvider {
        return AndroidStorageFilesProvider(context, accountId)
    }
}
