package app.smallthings.email.legacy.storage

import app.smallthings.email.compat.legacy.mailstore.MessageStoreFactory
import app.smallthings.email.legacy.mailstore.LockableDatabase
import app.smallthings.email.legacy.mailstore.SchemaDefinitionFactory
import app.smallthings.email.legacy.notification.NotificationStoreProvider
import app.smallthings.email.legacy.storage.messages.DefaultMessageStoreFactory
import app.smallthings.email.legacy.storage.notifications.LegacyMailNotificationStoreProvider
import app.smallthings.email.legacy.ui.settings.general.DefaultLocalStorageManager
import app.smallthings.email.legacy.ui.settings.general.LocalStorageManager
import app.smallthings.email.legacy.ui.settings.general.MailPartQuotaStore
import app.smallthings.email.legacy.ui.settings.general.MailPartStorage
import org.koin.dsl.module

val storageModule = module {
    single { MailPartStorage(get(), get(), get()) }
    single<MailPartQuotaStore> { get<MailPartStorage>() }
    single<LocalStorageManager> { DefaultLocalStorageManager(get(), get(), get(), get()) { get() } }
    single<SchemaDefinitionFactory> { LegacyMailSchemaDefinitionFactory() }
    single<MessageStoreFactory> {
        DefaultMessageStoreFactory(
            accountManager = get(),
            localStoreProvider = get(),
            storageFilesProviderFactory = get(),
            basicPartInfoExtractor = get(),
            generalSettingsManager = get(),
            localMessageUidPrefixProvider = get(),
        )
    }
    single<NotificationStoreProvider> {
        LegacyMailNotificationStoreProvider(localStoreProvider = get())
    }
}

class LegacyMailSchemaDefinitionFactory : SchemaDefinitionFactory {
    override fun createSchemaDefinition(): LockableDatabase.SchemaDefinition {
        return StoreSchemaDefinition()
    }
}
