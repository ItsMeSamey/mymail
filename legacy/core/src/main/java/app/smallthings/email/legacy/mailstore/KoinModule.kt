package app.smallthings.email.legacy.mailstore

import app.smallthings.email.compat.legacy.mailstore.DefaultFolderQueryRepository
import app.smallthings.email.compat.legacy.mailstore.MessageListRepository
import app.smallthings.email.compat.legacy.mailstore.MessageStoreManager
import app.smallthings.email.compat.legacy.mailstore.folder.DefaultFolderDetailsRepository
import app.smallthings.email.compat.legacy.mailstore.folder.DefaultRemoteFolderDetailsRepository
import app.smallthings.email.compat.legacy.mailstore.folder.DefaultRemoteFolderQueryRepository
import app.smallthings.email.compat.legacy.mailstore.folder.push.DefaultPushFolderTrackingRepository
import app.smallthings.email.compat.legacy.mailstore.folder.push.DefaultPushFoldersQueryRepository
import app.smallthings.email.legacy.mailstore.folder.DefaultOutboxFolderManager
import app.smallthings.email.legacy.message.extractors.AttachmentCounter
import app.smallthings.email.legacy.message.extractors.MessageFulltextCreator
import app.smallthings.email.legacy.message.extractors.MessagePreviewCreator
import app.smallthings.email.backend.api.BackendStorageFactory
import app.smallthings.email.core.common.cache.TimeLimitedCache
import app.smallthings.email.feature.mail.folder.api.OutboxFolderManager
import app.smallthings.email.feature.mail.folder.api.data.repository.FolderDetailsRepository
import app.smallthings.email.feature.mail.folder.api.data.repository.FolderQueryRepository
import app.smallthings.email.feature.mail.folder.api.data.repository.PushFolderTrackingRepository
import app.smallthings.email.feature.mail.folder.api.data.repository.PushFoldersQueryRepository
import app.smallthings.email.feature.mail.folder.api.data.repository.RemoteFolderDetailsRepository
import app.smallthings.email.feature.mail.folder.api.data.repository.RemoteFolderQueryRepository
import org.koin.dsl.module

val legacyMailStoreModule = module {
    single<PushFolderTrackingRepository> {
        DefaultPushFolderTrackingRepository(logger = get(), messageStoreManager = get())
    }
    single<PushFoldersQueryRepository> {
        DefaultPushFoldersQueryRepository(
            logger = get(),
            messageStoreManager = get(),
            remoteFolderDetailsRepository = get(),
        )
    }
    single<PushFoldersQueryRepository> {
        DefaultPushFoldersQueryRepository(
            logger = get(),
            messageStoreManager = get(),
            remoteFolderDetailsRepository = get(),
        )
    }
    single<FolderDetailsRepository> {
        DefaultFolderDetailsRepository(
            logger = get(),
            accountManager = get(),
            outboxFolderManager = get(),
            messageStoreManager = get(),
        )
    }
    single<RemoteFolderDetailsRepository> {
        DefaultRemoteFolderDetailsRepository(
            logger = get(),
            messageStoreManager = get(),
        )
    }
    single<RemoteFolderQueryRepository> {
        DefaultRemoteFolderQueryRepository(logger = get(), messageStoreManager = get())
    }
    single<FolderQueryRepository> {
        DefaultFolderQueryRepository(
            logger = get(),
            accountManager = get(),
            messageStoreManager = get(),
            outboxFolderManager = get(),
        )
    }
    single { MessageViewInfoExtractorFactory(get(), get(), get()) }
    single<StorageFilesProviderFactory> { AndroidStorageFilesProviderFactory(context = get()) }
    single { SpecialFolderSelectionStrategy() }
    single<BackendStorageFactory> {
        LegacyMailBackendStorageFactory(
            storageProvider = get(),
            accountManager = get(),
            folderQueryRepository = get(),
            messageStoreManager = get(),
            specialFolderUpdaterFactory = get(),
            saveMessageDataCreator = get(),
        )
    }
    factory {
        SpecialLocalFoldersCreator(
            accountManager = get(),
            localStoreProvider = get(),
            outboxFolderManager = get(),
        )
    }
    single { MessageStoreManager(messageStoreFactory = get()) }
    single { MessageRepository(messageStoreManager = get()) }
    factory { MessagePreviewCreator.newInstance() }
    factory { MessageFulltextCreator.newInstance() }
    factory { AttachmentCounter.newInstance() }
    factory {
        SaveMessageDataCreator(
            encryptionExtractor = get(),
            messagePreviewCreator = get(),
            messageFulltextCreator = get(),
            attachmentCounter = get(),
        )
    }
    single<MessageListRepository> { DefaultMessageListRepository(messageStoreManager = get()) }
    single<OutboxFolderManager> {
        DefaultOutboxFolderManager(
            logger = get(),
            localStoreProvider = get(),
            outboxFolderIdCache = TimeLimitedCache(),
        )
    }
}
