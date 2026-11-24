package app.smallthings.email.legacy.mailstore

import android.content.Context
import app.smallthings.email.compat.legacy.di.DI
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
    fun getInstance(accountId: AccountId): LocalStore {
        val context = DI.get(Context::class.java)
        val generalSettingsManager = DI.get(GeneralSettingsManager::class.java)
        val localMessageUidPrefixProvider = DI.get(LocalMessageUidPrefixProvider::class.java)

        return getInstanceById(accountId) {
            LocalStore.createInstance(accountId, context, generalSettingsManager, localMessageUidPrefixProvider)
        }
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
