package app.smallthings.email.feature.notification.api.sender.compat

import assertk.assertThat
import assertk.assertions.containsExactlyInAnyOrder
import assertk.assertions.hasSize
import kotlin.test.Test
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.feature.notification.api.NotificationId
import app.smallthings.email.feature.notification.api.command.NotificationCommandException
import app.smallthings.email.feature.notification.api.command.outcome.CommandExecutionFailed
import app.smallthings.email.feature.notification.api.command.outcome.NotificationCommandOutcome
import app.smallthings.email.feature.notification.api.command.outcome.Success
import app.smallthings.email.feature.notification.api.content.Notification
import app.smallthings.email.feature.notification.testing.fake.FakeNotification
import app.smallthings.email.feature.notification.testing.fake.command.FakeInAppNotificationCommand
import app.smallthings.email.feature.notification.testing.fake.command.FakeSystemNotificationCommand
import app.smallthings.email.feature.notification.testing.fake.sender.FakeNotificationSender

class NotificationSenderCompatTest {
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `send should call listener callback whenever a result is received`() {
        // Arrange
        val expectedResults = listOf<NotificationCommandOutcome<Notification>>(
            Outcome.success(Success(NotificationId(1), FakeInAppNotificationCommand())),
            Outcome.success(Success(NotificationId(1), FakeSystemNotificationCommand())),
            Outcome.failure(
                error = CommandExecutionFailed(
                    command = FakeSystemNotificationCommand(),
                    throwable = NotificationCommandException("What an issue?"),
                ),
            ),
        )
        val sender = FakeNotificationSender(results = expectedResults)
        val actualResults = mutableListOf<NotificationCommandOutcome<Notification>>()
        val listener = NotificationSenderCompat.OnResultListener { outcome ->
            actualResults += outcome
        }
        val testSubject = NotificationSenderCompat(
            notificationSender = sender,
            mainImmediateDispatcher = UnconfinedTestDispatcher(),
        )

        // Act
        testSubject.send(notification = FakeNotification(), listener)

        // Assert
        assertThat(actualResults).hasSize(expectedResults.size)
        assertThat(actualResults).containsExactlyInAnyOrder(elements = expectedResults.toTypedArray())
    }
}
