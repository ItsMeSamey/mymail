package app.smallthings.email.feature.notification.impl.inject

import app.smallthings.email.feature.notification.api.content.SystemNotification
import app.smallthings.email.feature.notification.api.receiver.NotificationNotifier
import app.smallthings.email.feature.notification.api.ui.dialog.ErrorNotificationsDialogFragmentFactory
import app.smallthings.email.feature.notification.impl.intent.action.AlarmPermissionMissingNotificationTapActionIntentCreator
import app.smallthings.email.feature.notification.impl.intent.action.DefaultNotificationActionIntentCreator
import app.smallthings.email.feature.notification.impl.intent.action.NotificationActionIntentCreator
import app.smallthings.email.feature.notification.impl.intent.action.UpdateServerSettingsNotificationActionIntentCreator
import app.smallthings.email.feature.notification.impl.receiver.AndroidSystemNotificationNotifier
import app.smallthings.email.feature.notification.impl.receiver.SystemNotificationNotifier
import app.smallthings.email.feature.notification.impl.ui.action.DefaultSystemNotificationActionCreator
import app.smallthings.email.feature.notification.impl.ui.action.NotificationActionCreator
import app.smallthings.email.feature.notification.impl.ui.dialog.ErrorNotificationsDialogFragment
import org.koin.android.ext.koin.androidApplication
import org.koin.core.module.Module
import org.koin.core.qualifier.named
import org.koin.dsl.module
import org.koin.dsl.onClose

internal actual val platformFeatureNotificationModule: Module = module {
    single<List<NotificationActionIntentCreator<*, *>>>(named<NotificationActionIntentCreator.TypeQualifier>()) {
        listOf(
            AlarmPermissionMissingNotificationTapActionIntentCreator(
                context = androidApplication(),
                logger = get(),
            ),
            UpdateServerSettingsNotificationActionIntentCreator(
                context = androidApplication(),
                logger = get(),
            ),
            // The Default implementation must always be the last.
            DefaultNotificationActionIntentCreator(
                logger = get(),
                applicationContext = androidApplication(),
            ),
        )
    }

    single<NotificationActionCreator<SystemNotification>>(named(NotificationActionCreator.TypeQualifier.System)) {
        DefaultSystemNotificationActionCreator(
            logger = get(),
            actionIntentCreators = get(named<NotificationActionIntentCreator.TypeQualifier>()),
        )
    }

    single<NotificationNotifier<SystemNotification>>(named<SystemNotificationNotifier>()) {
        AndroidSystemNotificationNotifier(
            logger = get(),
            applicationContext = androidApplication(),
            notificationRegistry = get(),
            notificationActionCreator = get(named(NotificationActionCreator.TypeQualifier.System)),
        )
    }.onClose { notifier ->
        notifier?.dispose()
    }

    factory<ErrorNotificationsDialogFragmentFactory> { ErrorNotificationsDialogFragment.Factory }
}
