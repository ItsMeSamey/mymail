package app.smallthings.email.feature.notification.testing.fake.receiver

import app.smallthings.email.feature.notification.api.NotificationRegistry
import app.smallthings.email.feature.notification.api.content.InAppNotification
import app.smallthings.email.feature.notification.testing.fake.FakeNotificationRegistry

open class FakeInAppNotificationNotifier(
    registry: NotificationRegistry = FakeNotificationRegistry(),
) : BaseFakeNotificationNotifier<InAppNotification>(registry)
