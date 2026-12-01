package app.smallthings.email.feature.notification.testing.fake.command

import app.smallthings.email.feature.notification.api.command.NotificationCommand
import app.smallthings.email.feature.notification.api.command.outcome.NotificationCommandOutcome
import app.smallthings.email.feature.notification.api.content.InAppNotification
import app.smallthings.email.feature.notification.api.receiver.NotificationNotifier
import app.smallthings.email.feature.notification.testing.fake.FakeInAppOnlyNotification
import app.smallthings.email.feature.notification.testing.fake.receiver.FakeInAppNotificationNotifier

class FakeInAppNotificationCommand(
    notification: InAppNotification = FakeInAppOnlyNotification(),
    notifier: NotificationNotifier<InAppNotification> = FakeInAppNotificationNotifier(),
) : NotificationCommand<InAppNotification>(notification, notifier) {
    override suspend fun execute(): NotificationCommandOutcome<InAppNotification> =
        error("not implemented")
}
