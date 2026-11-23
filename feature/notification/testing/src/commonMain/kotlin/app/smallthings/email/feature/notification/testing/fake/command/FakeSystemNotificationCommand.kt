package app.smallthings.email.feature.notification.testing.fake.command

import app.smallthings.email.feature.notification.api.command.NotificationCommand
import app.smallthings.email.feature.notification.api.command.outcome.NotificationCommandOutcome
import app.smallthings.email.feature.notification.api.content.SystemNotification
import app.smallthings.email.feature.notification.api.receiver.NotificationNotifier
import app.smallthings.email.feature.notification.testing.fake.FakeSystemOnlyNotification
import app.smallthings.email.feature.notification.testing.fake.receiver.FakeSystemNotificationNotifier

class FakeSystemNotificationCommand(
    notification: SystemNotification = FakeSystemOnlyNotification(),
    notifier: NotificationNotifier<SystemNotification> = FakeSystemNotificationNotifier(),
) : NotificationCommand<SystemNotification>(notification, notifier) {
    override suspend fun execute(): NotificationCommandOutcome<SystemNotification> =
        error("not implemented")
}
