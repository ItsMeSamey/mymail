package app.smallthings.email.feature.notification.api.sender.compat;


import java.util.ArrayList;
import java.util.List;

import kotlinx.coroutines.test.TestCoroutineDispatchersKt;
import net.thunderbird.components.core.outcome.Outcome;
import app.smallthings.email.feature.notification.api.command.outcome.CommandExecutionFailed;
import app.smallthings.email.feature.notification.api.command.outcome.Failure;
import app.smallthings.email.feature.notification.api.command.outcome.NotificationCommandOutcome;
import app.smallthings.email.feature.notification.api.command.outcome.Success;
import app.smallthings.email.feature.notification.api.content.Notification;
import app.smallthings.email.feature.notification.testing.fake.FakeNotification;
import app.smallthings.email.feature.notification.testing.fake.command.FakeInAppNotificationCommand;
import app.smallthings.email.feature.notification.testing.fake.command.FakeSystemNotificationCommand;
import app.smallthings.email.feature.notification.testing.fake.sender.FakeNotificationSender;
import org.jetbrains.annotations.NotNull;
import org.junit.Test;

import static org.junit.Assert.assertEquals;


public class NotificationSenderCompatJavaTest {
    @Test
    public void send_shouldCallListenerCallback_wheneverAResultIsReceived() {
        // Arrange
        @SuppressWarnings("unchecked") final List<
            Outcome<
                ? extends @NotNull Success<? extends @NotNull Notification>,
                ? extends @NotNull Failure<? extends @NotNull Notification>
                >
            > expectedResults = List.of(
            Outcome.Companion.success(NotificationCommandOutcome.Success(1, new FakeInAppNotificationCommand())),
            Outcome.Companion.success(NotificationCommandOutcome.Success(2, new FakeSystemNotificationCommand())),
            Outcome.Companion.failure(
                new CommandExecutionFailed<>(
                    new FakeSystemNotificationCommand(),
                    "What an issue?",
                    new IllegalStateException("What an issue?")
                )
            )
        );


        final FakeNotificationSender sender = new FakeNotificationSender(expectedResults);

        var results = new ArrayList<Outcome<? extends Success<? extends Notification>, ? extends Failure<? extends Notification>>>();
        var dispatcher = TestCoroutineDispatchersKt.UnconfinedTestDispatcher(null, null);
        var subject = new NotificationSenderCompat(sender, dispatcher);
        try {
            subject.send(new FakeNotification(), results::add);
            assertEquals(expectedResults, results);
        } finally {
            subject.dispose();
        }
    }
}
