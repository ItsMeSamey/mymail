package app.smallthings.email.legacy.storage.messages

import app.smallthings.email.compat.legacy.mailstore.ListenableMessageStore
import app.smallthings.email.compat.legacy.mailstore.MessageStoreFactory
import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import app.smallthings.email.legacy.mailstore.NotifierMessageStore
import app.smallthings.email.legacy.mailstore.StorageFilesProviderFactory
import app.smallthings.email.legacy.message.extractors.BasicPartInfoExtractor
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.account.requireAccount
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.message.list.LocalMessageUidPrefixProvider
import app.smallthings.email.feature.search.sql.StoreSql

class DefaultMessageStoreFactory(
    private val accountManager: LegacyAccountManager,
    private val localStoreProvider: LocalStoreProvider,
    private val storageFilesProviderFactory: StorageFilesProviderFactory,
    private val basicPartInfoExtractor: BasicPartInfoExtractor,
    private val generalSettingsManager: GeneralSettingsManager,
    private val localMessageUidPrefixProvider: LocalMessageUidPrefixProvider,
) : MessageStoreFactory {

    override fun create(accountId: AccountId): ListenableMessageStore {
        val account = accountManager.requireAccount(accountId)
        val localStore = localStoreProvider.getInstance(accountId)
        if (account.incomingServerSettings.host.isGoogle() ||
            account.outgoingServerSettings.host.isGoogle()
        ) {
            localStore.database.execute(false) { db -> db.execSQL(StoreSql.REPAIR_GMAIL_LABEL.sql) }
        }
        val storageFilesProvider = storageFilesProviderFactory.createStorageFilesProvider(account.id)
        val messageStore = LegacyMailMessageStore(
            localStore.database,
            storageFilesProvider,
            basicPartInfoExtractor,
            generalSettingsManager,
            account.id,
            localMessageUidPrefixProvider,
        )
        val notifierMessageStore = NotifierMessageStore(messageStore, localStore)
        return ListenableMessageStore(notifierMessageStore)
    }
}

private fun String.isGoogle(): Boolean =
    endsWith(".gmail.com", ignoreCase = true) || endsWith(".googlemail.com", ignoreCase = true)
