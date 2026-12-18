package app.smallthings.email.legacy.mailstore

import app.smallthings.email.compat.legacy.mailstore.MessageStoreManager
import app.smallthings.email.backend.api.BackendStorageFactory
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.preference.storage.StorageProvider
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.api.SpecialFolderUpdater
import app.smallthings.email.feature.mail.folder.api.data.repository.FolderQueryRepository

class LegacyMailBackendStorageFactory(
    private val storageProvider: StorageProvider,
    private val accountManager: LegacyAccountManager,
    private val folderQueryRepository: FolderQueryRepository,
    private val messageStoreManager: MessageStoreManager,
    private val specialFolderUpdaterFactory: SpecialFolderUpdater.Factory,
    private val saveMessageDataCreator: SaveMessageDataCreator,
) : BackendStorageFactory {
    override fun createBackendStorage(accountId: AccountId): LegacyMailBackendStorage {
        val messageStore = messageStoreManager.getMessageStore(accountId)
        val folderSettingsProvider = FolderSettingsProvider(storageProvider, accountManager, accountId)
        val specialFolderUpdater = specialFolderUpdaterFactory.create(accountId)
        val specialFolderListener = BackendFoldersRefreshListener { specialFolderUpdater.beginFolderRefresh() }
        val autoExpandFolderListener = AutoExpandFolderBackendFoldersRefreshListener(
            accountManager = accountManager,
            accountId = accountId,
            folderQueryRepository = folderQueryRepository,
        )
        val listeners = listOf(specialFolderListener, autoExpandFolderListener)
        return LegacyMailBackendStorage(
            messageStore = messageStore,
            folderSettingsProvider = folderSettingsProvider,
            saveMessageDataCreator = saveMessageDataCreator,
            listeners = listeners,
        )
    }
}
