package app.smallthings.email.legacy.account

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import app.smallthings.email.core.android.account.AccountDefaultsProvider
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.preference.storage.StorageProvider
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.storage.legacy.AccountStorageHandler
import app.smallthings.email.legacy.preferences.ImportedAccountPublisher
import org.koin.dsl.binds
import org.koin.dsl.module

internal val storageBackedImportAccountModule = module {
    single {
        FakeStorageBackedAccountManager(
            storageProvider = get(),
            accountStorageHandler = get(),
            accountDefaultsProvider = get(),
        )
    } binds arrayOf(LegacyAccountManager::class, ImportedAccountPublisher::class)
}

/** Loads accounts written to the test's preference storage instead of returning unstubbed mock results. */
class FakeStorageBackedAccountManager(
    private val storageProvider: StorageProvider,
    private val accountStorageHandler: AccountStorageHandler,
    private val accountDefaultsProvider: AccountDefaultsProvider,
) : LegacyAccountManager, ImportedAccountPublisher {
    override fun findAll(): List<LegacyAccount> {
        val storage = storageProvider.storage
        return storage.getStringOrNull("accountUuids")
            ?.split(',')
            ?.filter { it.isNotEmpty() }
            ?.map { accountId -> load(AccountIdFactory.of(accountId)) }
            ?: emptyList()
    }

    override fun findById(accountId: AccountId): LegacyAccount? =
        findAll().firstOrNull { it.id == accountId }

    override fun observeAll(): Flow<List<LegacyAccount>> = flowOf(findAll())

    override fun observeById(accountId: AccountId): Flow<LegacyAccount?> = flowOf(findById(accountId))

    override fun moveAccount(accountId: AccountId, newPosition: Int) = error("Not supported by this fake")

    override suspend fun create(account: LegacyAccount) = createSync(account)

    override fun createSync(account: LegacyAccount) {
        store(account, emptyMap())
    }

    override suspend fun publishImportedAccount(account: LegacyAccount, pendingFolderSettings: Map<String, String?>) {
        store(account, pendingFolderSettings)
    }

    private fun store(account: LegacyAccount, pendingFolderSettings: Map<String, String?>) {
        val editor = storageProvider.createStorageEditor()
        accountStorageHandler.save(account, storageProvider.storage, editor)
        pendingFolderSettings.forEach { (key, value) -> editor.putString(key, value) }
        check(editor.commit())
    }

    override suspend fun update(accountId: AccountId, transform: (LegacyAccount) -> LegacyAccount): LegacyAccount? =
        updateSync(accountId, transform)

    override fun updateSync(accountId: AccountId, transform: (LegacyAccount) -> LegacyAccount): LegacyAccount? =
        findById(accountId)?.let(transform)?.also { createSync(it) }

    private fun load(accountId: AccountId): LegacyAccount {
        val storage = storageProvider.storage
        val account = accountStorageHandler.load(accountId, storage)
        return accountDefaultsProvider.applyOverwrites(account, storage)
    }
}
