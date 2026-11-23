package app.smallthings.email.feature.notification.testing.fake.receiver

import app.smallthings.email.feature.notification.api.NotificationRegistry
import app.smallthings.email.feature.notification.api.content.SystemNotification
import app.smallthings.email.feature.notification.testing.fake.FakeNotificationRegistry

open class FakeSystemNotificationNotifier(
    registry: NotificationRegistry = FakeNotificationRegistry(),
) : BaseFakeNotificationNotifier<SystemNotification>(registry)
