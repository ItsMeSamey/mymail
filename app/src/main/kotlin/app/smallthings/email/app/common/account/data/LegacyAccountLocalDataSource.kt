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

    @Synchronized
    override fun loadAll(): List<LegacyAccount> {
        val storage = storageProvider.storage
        val accountUuids = storage.getStringOrNull("accountUuids") ?: return emptyList()

        return accountUuids.split(",")
            .filter { it.isNotEmpty() }
            .map { uuid ->
                val accountId = AccountIdFactory.of(uuid)
                loadInitializedAccount(accountId)
            }
    }

    @Synchronized
    override fun getById(accountId: AccountId): LegacyAccount? {
        val storage = storageProvider.storage
        val accountUuids = storage.getStringOrNull("accountUuids")?.split(",")
        if (accountUuids == null || accountId.toString() !in accountUuids) return null

        return loadInitializedAccount(accountId)
    }

    private fun loadInitializedAccount(accountId: AccountId): LegacyAccount {
        val before = storageProvider.storage
        if (accountStorageHandler.needsPrivacyInitialization(accountId, before)) {
            val editor = storageProvider.createStorageEditor()
            if (accountStorageHandler.initializePrivacySettings(accountId, before, editor)) {
                check(editor.commit()) { "Failed to initialize account privacy settings" }
            }
        }
        val storage = storageProvider.storage
        val account = accountStorageHandler.load(accountId, storage)
        return accountDefaultsProvider.applyOverwrites(account, storage)
    }

    @Synchronized
    override fun save(account: LegacyAccount, pendingFolderSettings: Map<String, String?>) {
        val editor = storageProvider.createStorageEditor()
        accountStorageHandler.save(account, storageProvider.storage, editor)
        pendingFolderSettings.forEach { (key, value) -> editor.putString(key, value) }
        check(editor.commit()) { "Failed to save account settings" }
    }

    @Synchronized
    override fun delete(accountId: AccountId) {
        val editor = storageProvider.createStorageEditor()
        accountStorageHandler.delete(accountId, storageProvider.storage, editor)
        check(editor.commit()) { "Failed to delete account settings" }
    }
}
