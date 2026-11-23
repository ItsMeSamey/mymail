package app.smallthings.email.legacy.notification

import org.koin.dsl.module

val notificationModule = module {
    single<NotificationActionCreator> {
        LegacyMailNotificationActionCreator(
            context = get(),
            defaultFolderProvider = get(),
            accountManager = get(),
            generalSettingsManager = get(),
        )
    }
    single<NotificationResourceProvider> { LegacyMailNotificationResourceProvider(get()) }
    single<NotificationStrategy> {
        LegacyMailNotificationStrategy(
            contactRepository = get(),
            generalSettingsManager = get(),
            accountManager = get(),
        )
    }
}
