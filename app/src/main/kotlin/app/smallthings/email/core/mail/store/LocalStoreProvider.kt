package app.smallthings.email.legacy.mailstore

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import app.smallthings.email.compat.legacy.di.DI
import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.message.list.LocalMessageUidPrefixProvider

class LocalStoreProvider {
    private val localStores = ConcurrentHashMap<AccountId, LocalStore>()
    private val accountLocks = ConcurrentHashMap<AccountId, Any>()

    /** Speculative reads may only use an already opened account store. */
    fun existingInstance(accountId: AccountId): LocalStore? = localStores[accountId]

    /**
     * Retrieves an instance of [LocalStore] associated with the specified [AccountId].
     *
     * @param accountId The unique identifier of the account for which the [LocalStore] instance is to be retrieved.
     * @return An instance of [LocalStore] corresponding to the given [accountId], or `null` if no such instance exists.
     */
    @Throws(MessagingException::class)
    fun getInstance(accountId: AccountId): LocalStore = getInstanceById(accountId) { openStore(accountId) }

    /**
     * Prepare storage for an unpublished account under the ordinary per-account store lock.
     * Existing files are checked read-only before a new read/write handle is opened; only that independent
     * handle is closed here, without removing the database or attachments.
     */
    internal fun <T> withUnpublishedStore(accountId: AccountId, block: (LocalStore) -> T): T {
        synchronized(accountLocks.getOrPut(accountId) { Any() }) {
            val cached = localStores[accountId]
            if (cached != null) return block(cached)

            validateUnpublishedStore(accountId)
            val store = openStore(accountId)
            return Closeable { store.database.close() }.use { block(store) }
        }
    }

    private fun validateUnpublishedStore(accountId: AccountId) {
        val file = DI.get(StorageFilesProviderFactory::class.java).createStorageFilesProvider(accountId).getDatabaseFile()
        if (!file.exists() || file.length() == 0L) return

        val schemaVersion = DI.get(SchemaDefinitionFactory::class.java).createSchemaDefinition().version
        val flags = SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS
        SQLiteDatabase.openDatabase(file.path, null, flags) {
            // Read-only preflight must never remove a corrupt existing database.
        }.use { database ->
            if (database.version == schemaVersion) return
            if (database.version != 0) throw SQLiteException("Unsupported mail database schema version")
            database.rawQuery(
                "SELECT 1 FROM sqlite_master WHERE name NOT GLOB 'sqlite_*' AND name != 'android_metadata' LIMIT 1",
                null,
            ).use { cursor ->
                if (cursor.moveToFirst()) throw SQLiteException("Cannot initialize a non-empty unversioned mail database")
            }
        }
    }

    private fun openStore(accountId: AccountId): LocalStore {
        val context = DI.get(Context::class.java)
        val generalSettingsManager = DI.get(GeneralSettingsManager::class.java)
        val localMessageUidPrefixProvider = DI.get(LocalMessageUidPrefixProvider::class.java)
        return LocalStore.createInstance(accountId, context, generalSettingsManager, localMessageUidPrefixProvider)
    }

    private fun getInstanceById(accountId: AccountId, create: () -> LocalStore): LocalStore {
        // Serialize store initialization separately for each account.
        synchronized(accountLocks.getOrPut(accountId) { Any() }) {
            // Creating a LocalStore instance will create or upgrade the database if
            // necessary. This could take some time.
            return localStores.getOrPut(accountId) {
                create()
            }
        }
    }

    fun removeInstance(accountId: AccountId) {
        localStores.remove(accountId)
    }
}
