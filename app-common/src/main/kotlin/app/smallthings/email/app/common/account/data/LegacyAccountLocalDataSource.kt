package app.smallthings.email.app.common.account.data

import app.smallthings.email.core.android.account.AccountDefaultsProvider
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.preference.storage.StorageProvider
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.storage.legacy.AccountStorageHandler

internal class LegacyAccountLocalDataSource(
    private val storageProvider: StorageProvider,
    private val accountStorageHandler: AccountStorageHandler,
    private val accountDefaultsProvider: AccountDefaultsProvider,
) : AccountLocalDataSource {

    override fun loadAll(): List<LegacyAccount> {
        val storage = storageProvider.storage
        val accountUuids = storage.getStringOrNull("accountUuids") ?: return emptyList()

        return accountUuids.split(",")
            .filter { it.isNotEmpty() }
            .map { uuid ->
                val accountId = AccountIdFactory.of(uuid)
                val account = accountStorageHandler.load(accountId, storage)
                accountDefaultsProvider.applyOverwrites(account, storage)
            }
    }

    override fun getById(accountId: AccountId): LegacyAccount? {
        val storage = storageProvider.storage
        val accountUuids = storage.getStringOrNull("accountUuids")?.split(",")
        if (accountUuids == null || accountId.toString() !in accountUuids) return null

        val account = accountStorageHandler.load(accountId, storage)
        return accountDefaultsProvider.applyOverwrites(account, storage)
    }

    override fun save(account: LegacyAccount) {
        val editor = storageProvider.createStorageEditor()
        accountStorageHandler.save(account, storageProvider.storage, editor)
        check(editor.commit()) { "Failed to save account settings" }
    }

    override fun delete(accountId: AccountId) {
        val editor = storageProvider.createStorageEditor()
        accountStorageHandler.delete(accountId, storageProvider.storage, editor)
        check(editor.commit()) { "Failed to delete account settings" }
    }
}
