package app.smallthings.email.legacy.storage

import app.smallthings.email.compat.legacy.mailstore.MessageStoreFactory
import app.smallthings.email.legacy.mailstore.SchemaDefinitionFactory
import app.smallthings.email.legacy.notification.NotificationStoreProvider
import app.smallthings.email.legacy.storage.messages.DefaultMessageStoreFactory
import app.smallthings.email.legacy.storage.notifications.LegacyMailNotificationStoreProvider
import org.koin.dsl.module

val storageModule = module {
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
