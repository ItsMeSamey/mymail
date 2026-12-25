package app.smallthings.email.app.common.account.data

import app.smallthings.email.core.android.account.AccountDefaultsProvider
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.common.cache.Cache
import app.smallthings.email.core.common.cache.InMemoryCache
import app.smallthings.email.core.common.cache.SynchronizedCache
import app.smallthings.email.core.preference.storage.StorageProvider
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.storage.AccountStorageHandler
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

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

/**
 * An in-memory cache for [LegacyAccount] instances in the data layer.
 */
internal class LegacyInMemoryAccountCache(
    private val delegateCache: Cache<AccountId, LegacyAccount> = SynchronizedCache(
        delegateCache = InMemoryCache(),
    ),
) : LegacyAccountCache {

    private val accountsFlowState = MutableStateFlow<List<LegacyAccount>>(emptyList())
    override fun observeAll(): StateFlow<List<LegacyAccount>> = accountsFlowState.asStateFlow()

    override fun findAll(): List<LegacyAccount> = accountsFlowState.value

    override fun findById(accountId: AccountId): LegacyAccount? {
        return delegateCache[accountId]
    }

    override fun update(account: LegacyAccount) {
        delegateCache[account.id] = account
        accountsFlowState.update { current ->
            val index = current.indexOfFirst { it.id == account.id }
            if (index != -1) {
                current.toMutableList().apply { set(index, account) }
            } else {
                current + account
            }
        }
    }

    override fun updateAll(accounts: List<LegacyAccount>) {
        delegateCache.clear()
        accounts.forEach { account ->
            delegateCache[account.id] = account
        }
        accountsFlowState.value = accounts
    }

    override fun delete(accountId: AccountId) {
        accountsFlowState.update { current ->
            val updated = current.filterNot { it.id == accountId }
            delegateCache.clear()
            updated.forEach { account ->
                delegateCache[account.id] = account
            }
            updated
        }
    }

    override fun deleteAll() {
        delegateCache.clear()
        accountsFlowState.value = emptyList()
    }
}
