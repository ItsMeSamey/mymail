package app.smallthings.email.feature.notification.impl.inject

import app.smallthings.email.feature.notification.api.NotificationManager
import app.smallthings.email.feature.notification.api.NotificationRegistry
import app.smallthings.email.feature.notification.api.content.InAppNotification
import app.smallthings.email.feature.notification.api.dismisser.NotificationDismisser
import app.smallthings.email.feature.notification.api.receiver.InAppNotificationStream
import app.smallthings.email.feature.notification.api.receiver.NotificationNotifier
import app.smallthings.email.feature.notification.api.receiver.SystemNotificationStream
import app.smallthings.email.feature.notification.api.sender.NotificationSender
import app.smallthings.email.feature.notification.impl.DefaultNotificationManager
import app.smallthings.email.feature.notification.impl.DefaultNotificationRegistry
import app.smallthings.email.feature.notification.impl.dismisser.DefaultNotificationDismisser
import app.smallthings.email.feature.notification.impl.receiver.DefaultInAppNotificationStream
import app.smallthings.email.feature.notification.impl.receiver.DefaultSystemNotificationStream
import app.smallthings.email.feature.notification.impl.receiver.InAppNotificationNotifier
import app.smallthings.email.feature.notification.impl.receiver.SystemNotificationNotifier
import app.smallthings.email.feature.notification.impl.sender.DefaultNotificationSender
import org.koin.core.module.Module
import org.koin.core.qualifier.named
import org.koin.dsl.binds
import org.koin.dsl.module

internal expect val platformFeatureNotificationModule: Module

val featureNotificationModule = module {
    includes(platformFeatureNotificationModule)

    single<DefaultNotificationRegistry> { DefaultNotificationRegistry() } binds arrayOf(NotificationRegistry::class)

    single<NotificationNotifier<InAppNotification>>(named<InAppNotificationNotifier>()) {
        InAppNotificationNotifier(
            logger = get(),
            notificationRegistry = get(),
        )
    }

    single<NotificationSender> {
        DefaultNotificationSender(
            logger = get(),
            featureFlagProvider = get(),
            systemNotificationNotifier = get(named<SystemNotificationNotifier>()),
            inAppNotificationNotifier = get(named<InAppNotificationNotifier>()),
        )
    }

    single<NotificationDismisser> {
        DefaultNotificationDismisser(
            logger = get(),
            featureFlagProvider = get(),
            notificationRegistry = get(),
            systemNotificationNotifier = get(named<SystemNotificationNotifier>()),
            inAppNotificationNotifier = get(named<InAppNotificationNotifier>()),
        )
    }

    single<NotificationManager> {
        DefaultNotificationManager(
            notificationSender = get(),
            notificationDismisser = get(),
        )
    }

    single<InAppNotificationStream> { DefaultInAppNotificationStream(registry = get()) }
    single<SystemNotificationStream> { DefaultSystemNotificationStream(registry = get()) }
}
