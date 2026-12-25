package app.smallthings.email.feature.notification.impl.command

import app.smallthings.email.core.featureflag.FeatureFlagKey
import app.smallthings.email.core.featureflag.FeatureFlagProvider
import app.smallthings.email.core.featureflag.FeatureFlagResult
import app.smallthings.email.core.featureflag.keys.GeneratedFeatureFlagKey
import app.smallthings.email.feature.notification.api.NotificationRegistry
import app.smallthings.email.feature.notification.api.NotificationSeverity
import app.smallthings.email.feature.notification.api.command.outcome.CommandExecutionFailed
import app.smallthings.email.feature.notification.api.command.outcome.Success
import app.smallthings.email.feature.notification.api.command.outcome.UnsupportedCommand
import app.smallthings.email.feature.notification.api.content.InAppNotification
import app.smallthings.email.feature.notification.api.content.SystemNotification
import app.smallthings.email.feature.notification.api.receiver.NotificationNotifier
import app.smallthings.email.feature.notification.testing.fake.FakeNotification
import app.smallthings.email.feature.notification.testing.fake.FakeNotificationRegistry
import app.smallthings.email.feature.notification.testing.fake.FakeSystemOnlyNotification
import app.smallthings.email.feature.notification.testing.fake.receiver.FakeInAppNotificationNotifier
import app.smallthings.email.feature.notification.testing.fake.receiver.FakeSystemNotificationNotifier
import assertk.all
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.prop
import kotlin.test.Test
import kotlinx.coroutines.test.runTest
import net.thunderbird.components.core.logging.testing.TestLogger
import net.thunderbird.components.core.outcome.Outcome

class DismissInAppNotificationCommandTest {
    @Test
    fun `execute should return Failure when display_in_app_notifications feature flag is Disabled`() =
        runTest {
            // Arrange
            val testSubject = createTestSubject(
                featureFlagProvider = { key ->
                    when (key) {
                        GeneratedFeatureFlagKey.DISPLAY_IN_APP_NOTIFICATIONS -> FeatureFlagResult.Disabled
                        else -> FeatureFlagResult.Enabled
                    }
                },
                notificationRegistry = FakeNotificationRegistry(),
            )

            // Act
            val outcome = testSubject.execute()

            // Assert
            assertThat(outcome)
                .isInstanceOf<Outcome.Failure<UnsupportedCommand<InAppNotification>>>()
                .prop("error") { it.error }
                .all {
                    prop(UnsupportedCommand<InAppNotification>::command)
                        .isEqualTo(testSubject)
                    prop(UnsupportedCommand<InAppNotification>::reason)
                        .isInstanceOf<UnsupportedCommand.Reason.FeatureFlagDisabled>()
                        .prop(UnsupportedCommand.Reason.FeatureFlagDisabled::key)
                        .isEqualTo(GeneratedFeatureFlagKey.DISPLAY_IN_APP_NOTIFICATIONS)
                }
        }

    @Test
    fun `execute should return Failure when display_in_app_notifications feature flag is Unavailable`() =
        runTest {
            // Arrange
            val testSubject = createTestSubject(
                featureFlagProvider = { key ->
                    when (key) {
                        GeneratedFeatureFlagKey.DISPLAY_IN_APP_NOTIFICATIONS -> FeatureFlagResult.Unavailable
                        else -> FeatureFlagResult.Enabled
                    }
                },
                notificationRegistry = FakeNotificationRegistry(),
            )

            // Act
            val outcome = testSubject.execute()

            // Assert
            assertThat(outcome)
                .isInstanceOf<Outcome.Failure<UnsupportedCommand<InAppNotification>>>()
                .prop("error") { it.error }
                .all {
                    prop(UnsupportedCommand<InAppNotification>::command)
                        .isEqualTo(testSubject)
                    prop(UnsupportedCommand<InAppNotification>::reason)
                        .isInstanceOf<UnsupportedCommand.Reason.FeatureFlagDisabled>()
                        .prop(UnsupportedCommand.Reason.FeatureFlagDisabled::key)
                        .isEqualTo(GeneratedFeatureFlagKey.DISPLAY_IN_APP_NOTIFICATIONS)
                }
        }

    @Test
    fun `execute should return Success when feature flag Enabled and notification registered`() = runTest {
        // Arrange
        val notification = FakeNotification()
        val registry = FakeNotificationRegistry().apply {
            register(notification)
        }
        val notifier = FakeInAppNotificationNotifier()
        val testSubject = createTestSubject(
            notification = notification,
            notifier = notifier,
            notificationRegistry = registry,
        )
        val expectedId = registry.getValue(notification)

        // Act
        val outcome = testSubject.execute()

        // Assert
        assertThat(outcome)
            .isInstanceOf<Outcome.Success<Success<InAppNotification>>>()
            .prop("data") { it.data }
            .all {
                prop(Success<InAppNotification>::command)
                    .isEqualTo(testSubject)
                prop(Success<InAppNotification>::notificationId)
                    .isEqualTo(expectedId)
            }

        assertThat(notifier.dismissedNotificationIds).containsExactly(expectedId)
    }

    @Test
    fun `execute should return Failure when notification not registered`() = runTest {
        // Arrange
        val notification = FakeNotification()
        val registry = FakeNotificationRegistry() // empty, not registered
        val notifier = FakeInAppNotificationNotifier()
        val testSubject = createTestSubject(
            notification = notification,
            notifier = notifier,
            notificationRegistry = registry,
        )

        // Act
        val outcome = testSubject.execute()

        // Assert
        assertThat(outcome)
            .isInstanceOf<Outcome.Failure<CommandExecutionFailed<InAppNotification>>>()
            .prop("error") { it.error }
            .all {
                prop(CommandExecutionFailed<InAppNotification>::command)
                    .isEqualTo(testSubject)
                prop(CommandExecutionFailed<InAppNotification>::message)
                    .isEqualTo("Notification is not registered in the NotificationRegistry.")
            }

        assertThat(notifier.dismissedNotificationIds).isEmpty()
    }

    private fun createTestSubject(
        notification: InAppNotification = FakeNotification(),
        featureFlagProvider: FeatureFlagProvider = FeatureFlagProvider { FeatureFlagResult.Enabled },
        notifier: NotificationNotifier<InAppNotification> = FakeInAppNotificationNotifier(),
        notificationRegistry: NotificationRegistry = FakeNotificationRegistry(),
    ): DismissInAppNotificationCommand {
        val logger = TestLogger()
        return DismissInAppNotificationCommand(
            logger = logger,
            featureFlagProvider = featureFlagProvider,
            notificationRegistry = notificationRegistry,
            notification = notification,
            notifier = notifier,
        )
    }
}

@Suppress("MaxLineLength")
class DismissSystemNotificationCommandTest {
    @Test
    fun `execute should return Failure when use_notification_sender_for_system_notifications feature flag is Disabled`() =
        runTest {
            // Arrange
            val testSubject = createTestSubject(
                featureFlagProvider = { key ->
                    when (key) {
                        GeneratedFeatureFlagKey.USE_NOTIFICATION_SENDER_FOR_SYSTEM_NOTIFICATIONS ->
                            FeatureFlagResult.Disabled

                        else -> FeatureFlagResult.Enabled
                    }
                },
                notificationRegistry = FakeNotificationRegistry(),
            )

            // Act
            val outcome = testSubject.execute()

            // Assert
            assertThat(outcome)
                .isInstanceOf<Outcome.Failure<UnsupportedCommand<SystemNotification>>>()
                .prop("error") { it.error }
                .all {
                    prop(UnsupportedCommand<SystemNotification>::command)
                        .isEqualTo(testSubject)
                    prop(UnsupportedCommand<SystemNotification>::reason)
                        .isInstanceOf<UnsupportedCommand.Reason.FeatureFlagDisabled>()
                        .prop(UnsupportedCommand.Reason.FeatureFlagDisabled::key)
                        .isEqualTo(GeneratedFeatureFlagKey.USE_NOTIFICATION_SENDER_FOR_SYSTEM_NOTIFICATIONS)
                }
        }

    @Test
    fun `execute should return Failure when use_notification_sender_for_system_notifications feature flag is Unavailable`() =
        runTest {
            // Arrange
            val testSubject = createTestSubject(
                featureFlagProvider = { key ->
                    when (key) {
                        GeneratedFeatureFlagKey.USE_NOTIFICATION_SENDER_FOR_SYSTEM_NOTIFICATIONS ->
                            FeatureFlagResult.Unavailable

                        else -> FeatureFlagResult.Enabled
                    }
                },
                notificationRegistry = FakeNotificationRegistry(),
            )

            // Act
            val outcome = testSubject.execute()

            // Assert
            assertThat(outcome)
                .isInstanceOf<Outcome.Failure<UnsupportedCommand<SystemNotification>>>()
                .prop("error") { it.error }
                .all {
                    prop(UnsupportedCommand<SystemNotification>::command)
                        .isEqualTo(testSubject)
                    prop(UnsupportedCommand<SystemNotification>::reason)
                        .isInstanceOf<UnsupportedCommand.Reason.FeatureFlagDisabled>()
                        .prop(UnsupportedCommand.Reason.FeatureFlagDisabled::key)
                        .isEqualTo(GeneratedFeatureFlagKey.USE_NOTIFICATION_SENDER_FOR_SYSTEM_NOTIFICATIONS)
                }
        }

    @Test
    fun `execute should return Success when feature flag Enabled and notification registered`() = runTest {
        // Arrange
        val notification = FakeNotification()
        val registry = FakeNotificationRegistry().apply {
            register(notification)
        }
        val notifier = FakeSystemNotificationNotifier()
        val testSubject = createTestSubject(
            notification = notification,
            notifier = notifier,
            notificationRegistry = registry,
        )
        val expectedId = registry.getValue(notification)

        // Act
        val outcome = testSubject.execute()

        // Assert
        assertThat(outcome)
            .isInstanceOf<Outcome.Success<Success<SystemNotification>>>()
            .prop("data") { it.data }
            .all {
                prop(Success<SystemNotification>::command)
                    .isEqualTo(testSubject)
                prop(Success<SystemNotification>::notificationId)
                    .isEqualTo(expectedId)
            }

        assertThat(notifier.dismissedNotificationIds).containsExactly(expectedId)
    }

    @Test
    fun `execute should return Failure when notification not registered`() = runTest {
        // Arrange
        val notification = FakeNotification()
        val registry = FakeNotificationRegistry()
        val notifier = FakeSystemNotificationNotifier()
        val testSubject = createTestSubject(
            notification = notification,
            notifier = notifier,
            notificationRegistry = registry,
        )

        // Act
        val outcome = testSubject.execute()

        // Assert
        assertThat(outcome)
            .isInstanceOf<Outcome.Failure<CommandExecutionFailed<SystemNotification>>>()
            .prop("error") { it.error }
            .all {
                prop(CommandExecutionFailed<SystemNotification>::command)
                    .isEqualTo(testSubject)
                prop(CommandExecutionFailed<SystemNotification>::message)
                    .isEqualTo("Notification is not registered in the NotificationRegistry.")
            }

        assertThat(notifier.dismissedNotificationIds).isEmpty()
    }

    private fun createTestSubject(
        notification: SystemNotification = FakeNotification(),
        featureFlagProvider: FeatureFlagProvider = FeatureFlagProvider { FeatureFlagResult.Enabled },
        notifier: NotificationNotifier<SystemNotification> = FakeSystemNotificationNotifier(),
        notificationRegistry: NotificationRegistry = FakeNotificationRegistry(),
    ): DismissSystemNotificationCommand {
        val logger = TestLogger()
        return DismissSystemNotificationCommand(
            logger = logger,
            featureFlagProvider = featureFlagProvider,
            notificationRegistry = notificationRegistry,
            notification = notification,
            notifier = notifier,
        )
    }
}

@Suppress("MaxLineLength")
class DisplayInAppNotificationCommandTest {
    @Test
    fun `execute should return Failure when display_in_app_notifications feature flag is Disabled`() =
        runTest {
            // Arrange
            val testSubject = createTestSubject(
                featureFlagProvider = { key ->
                    when (key) {
                        GeneratedFeatureFlagKey.DISPLAY_IN_APP_NOTIFICATIONS -> FeatureFlagResult.Disabled
                        else -> FeatureFlagResult.Enabled
                    }
                },
            )

            // Act
            val outcome = testSubject.execute()

            // Assert
            assertThat(outcome)
                .isInstanceOf<Outcome.Failure<UnsupportedCommand<InAppNotification>>>()
                .prop("error") { it.error }
                .all {
                    prop(UnsupportedCommand<InAppNotification>::command)
                        .isEqualTo(testSubject)
                    prop(UnsupportedCommand<InAppNotification>::reason)
                        .isInstanceOf<UnsupportedCommand.Reason.FeatureFlagDisabled>()
                        .prop(UnsupportedCommand.Reason.FeatureFlagDisabled::key)
                        .isEqualTo(GeneratedFeatureFlagKey.DISPLAY_IN_APP_NOTIFICATIONS)
                }
        }

    @Test
    fun `execute should return Failure when display_in_app_notifications feature flag is Unavailable`() =
        runTest {
            // Arrange
            val testSubject = createTestSubject(
                featureFlagProvider = { key ->
                    when (key) {
                        GeneratedFeatureFlagKey.DISPLAY_IN_APP_NOTIFICATIONS -> FeatureFlagResult.Unavailable
                        else -> FeatureFlagResult.Enabled
                    }
                },
            )

            // Act
            val outcome = testSubject.execute()

            // Assert
            assertThat(outcome)
                .isInstanceOf<Outcome.Failure<UnsupportedCommand<InAppNotification>>>()
                .prop("error") { it.error }
                .all {
                    prop(UnsupportedCommand<InAppNotification>::command)
                        .isEqualTo(testSubject)
                    prop(UnsupportedCommand<InAppNotification>::reason)
                        .isInstanceOf<UnsupportedCommand.Reason.FeatureFlagDisabled>()
                        .prop(UnsupportedCommand.Reason.FeatureFlagDisabled::key)
                        .isEqualTo(GeneratedFeatureFlagKey.DISPLAY_IN_APP_NOTIFICATIONS)
                }
        }

    @Test
    fun `execute should return Success when display_in_app_notifications feature flag is Enabled`() =
        runTest {
            // Arrange
            val notification = FakeNotification(
                severity = NotificationSeverity.Information,
            )
            val notificationRegistry = FakeNotificationRegistry()
            val notifier = FakeInAppNotificationNotifier(notificationRegistry)
            val testSubject = createTestSubject(
                notification = notification,
                notifier = notifier,
            )

            // Act
            val outcome = testSubject.execute()

            // Assert
            assertThat(outcome)
                .isInstanceOf<Outcome.Success<Success<InAppNotification>>>()
                .prop("data") { it.data }
                .all {
                    prop(Success<InAppNotification>::command)
                        .isEqualTo(testSubject)
                    prop(Success<InAppNotification>::notificationId)
                        .isEqualTo(notificationRegistry.getValue(notification))
                }

            assertThat(notifier.shownNotifications).containsExactly(notification)
        }

    private fun createTestSubject(
        notification: InAppNotification = FakeNotification(),
        featureFlagProvider: FeatureFlagProvider = FeatureFlagProvider { FeatureFlagResult.Enabled },
        notifier: NotificationNotifier<InAppNotification> = FakeInAppNotificationNotifier(),
    ): DisplayInAppNotificationCommand {
        val logger = TestLogger()
        return DisplayInAppNotificationCommand(
            logger = logger,
            featureFlagProvider = featureFlagProvider,
            notification = notification,
            notifier = notifier,
        )
    }
}

@Suppress("MaxLineLength")
class DisplaySystemNotificationCommandTest {
    @Test
    fun `execute should return Failure when use_notification_sender_for_system_notifications feature flag is Disabled`() =
        runTest {
            // Arrange
            val testSubject = createTestSubject(
                featureFlagProvider = { key ->
                    when (key) {
                        GeneratedFeatureFlagKey.USE_NOTIFICATION_SENDER_FOR_SYSTEM_NOTIFICATIONS ->
                            FeatureFlagResult.Disabled

                        else -> FeatureFlagResult.Enabled
                    }
                },
            )

            // Act
            val outcome = testSubject.execute()

            // Assert
            assertThat(outcome)
                .isInstanceOf<Outcome.Failure<UnsupportedCommand<SystemNotification>>>()
                .prop("error") { it.error }
                .all {
                    prop(UnsupportedCommand<SystemNotification>::command)
                        .isEqualTo(testSubject)
                    prop(UnsupportedCommand<SystemNotification>::reason)
                        .isInstanceOf<UnsupportedCommand.Reason.FeatureFlagDisabled>()
                        .prop(UnsupportedCommand.Reason.FeatureFlagDisabled::key)
                        .isEqualTo(GeneratedFeatureFlagKey.USE_NOTIFICATION_SENDER_FOR_SYSTEM_NOTIFICATIONS)
                }
        }

    @Test
    fun `execute should return Failure when use_notification_sender_for_system_notifications feature flag is Unavailable`() =
        runTest {
            // Arrange
            val testSubject = createTestSubject(
                featureFlagProvider = { key ->
                    when (key) {
                        GeneratedFeatureFlagKey.USE_NOTIFICATION_SENDER_FOR_SYSTEM_NOTIFICATIONS ->
                            FeatureFlagResult.Unavailable

                        else -> FeatureFlagResult.Enabled
                    }
                },
            )

            // Act
            val outcome = testSubject.execute()

            // Assert
            assertThat(outcome)
                .isInstanceOf<Outcome.Failure<UnsupportedCommand<SystemNotification>>>()
                .prop("error") { it.error }
                .all {
                    prop(UnsupportedCommand<SystemNotification>::command)
                        .isEqualTo(testSubject)
                    prop(UnsupportedCommand<SystemNotification>::reason)
                        .isInstanceOf<UnsupportedCommand.Reason.FeatureFlagDisabled>()
                        .prop(UnsupportedCommand.Reason.FeatureFlagDisabled::key)
                        .isEqualTo(GeneratedFeatureFlagKey.USE_NOTIFICATION_SENDER_FOR_SYSTEM_NOTIFICATIONS)
                }
        }

    @Test
    fun `execute should return Failure when the app is in the foreground, notification is also InApp and severity is not Fatal or Critical`() =
        runTest {
            // Arrange
            val notification = FakeNotification(
                severity = NotificationSeverity.Information,
            )
            val testSubject = createTestSubject(
                notification = notification,
                // TODO(#9391): Verify if the app is backgrounded.
                isAppInBackground = { false },
            )

            // Act
            val outcome = testSubject.execute()

            // Assert
            assertThat(outcome)
                .isInstanceOf<Outcome.Failure<CommandExecutionFailed<SystemNotification>>>()
                .prop("error") { it.error }
                .all {
                    prop(CommandExecutionFailed<SystemNotification>::command)
                        .isEqualTo(testSubject)
                }
        }

    @Test
    fun `execute should return Success when the app is in the background`() =
        runTest {
            // Arrange
            val notification = FakeNotification(
                severity = NotificationSeverity.Information,
            )
            val notificationRegistry = FakeNotificationRegistry()
            val notifier = FakeSystemNotificationNotifier(notificationRegistry)
            val testSubject = createTestSubject(
                notification = notification,
                // TODO(#9391): Verify if the app is backgrounded.
                isAppInBackground = { true },
                notifier = notifier,
            )

            // Act
            val outcome = testSubject.execute()

            // Assert
            assertThat(outcome)
                .isInstanceOf<Outcome.Success<Success<SystemNotification>>>()
                .prop("data") { it.data }
                .all {
                    prop(Success<SystemNotification>::command)
                        .isEqualTo(testSubject)
                    prop(Success<SystemNotification>::notificationId)
                        .isEqualTo(notificationRegistry.getValue(notification))
                }

            assertThat(notifier.shownNotifications).containsExactly(notification)
        }

    @Test
    fun `execute should return Success when the notification severity is Fatal`() =
        runTest {
            // Arrange
            val notification = FakeNotification(
                severity = NotificationSeverity.Fatal,
            )
            val notificationRegistry = FakeNotificationRegistry()
            val notifier = FakeSystemNotificationNotifier(notificationRegistry)
            val testSubject = createTestSubject(
                notification = notification,
                // TODO(#9391): Verify if the app is backgrounded.
                isAppInBackground = { false },
                notifier = notifier,
            )

            // Act
            val outcome = testSubject.execute()

            // Assert
            assertThat(outcome)
                .isInstanceOf<Outcome.Success<Success<SystemNotification>>>()
                .prop("data") { it.data }
                .all {
                    prop(Success<SystemNotification>::command)
                        .isEqualTo(testSubject)
                    prop(Success<SystemNotification>::notificationId)
                        .isEqualTo(notificationRegistry.getValue(notification))
                }

            assertThat(notifier.shownNotifications).containsExactly(notification)
        }

    @Test
    fun `execute should return Success when the notification severity is Critical`() =
        runTest {
            // Arrange
            val notification = FakeNotification(
                severity = NotificationSeverity.Critical,
            )
            val notificationRegistry = FakeNotificationRegistry()
            val notifier = FakeSystemNotificationNotifier(notificationRegistry)
            val testSubject = createTestSubject(
                notification = notification,
                // TODO(#9391): Verify if the app is backgrounded.
                isAppInBackground = { false },
                notifier = notifier,
            )

            // Act
            val outcome = testSubject.execute()

            // Assert
            assertThat(outcome)
                .isInstanceOf<Outcome.Success<Success<SystemNotification>>>()
                .prop("data") { it.data }
                .all {
                    prop(Success<SystemNotification>::command)
                        .isEqualTo(testSubject)
                    prop(Success<SystemNotification>::notificationId)
                        .isEqualTo(notificationRegistry.getValue(notification))
                }

            assertThat(notifier.shownNotifications).containsExactly(notification)
        }

    @Test
    fun `execute should return Success when the notification the app is not in background and notification is not an in-app notification`() =
        runTest {
            // Arrange
            val notification = FakeSystemOnlyNotification(
                severity = NotificationSeverity.Information,
            )
            val notificationRegistry = FakeNotificationRegistry()
            val notifier = FakeSystemNotificationNotifier(notificationRegistry)
            val testSubject = createTestSubject(
                notification = notification,
                // TODO(#9391): Verify if the app is backgrounded.
                isAppInBackground = { false },
                notifier = notifier,
            )

            // Act
            val outcome = testSubject.execute()

            // Assert
            assertThat(outcome)
                .isInstanceOf<Outcome.Success<Success<SystemNotification>>>()
                .prop("data") { it.data }
                .all {
                    prop(Success<SystemNotification>::command)
                        .isEqualTo(testSubject)
                    prop(Success<SystemNotification>::notificationId)
                        .isEqualTo(notificationRegistry.getValue(notification))
                }

            assertThat(notifier.shownNotifications).containsExactly(notification)
        }

    @Test
    fun `display diagnostics omit notification title and content`() = runTest {
        val logger = TestLogger()
        val notification = FakeSystemOnlyNotification(
            title = "private fixture subject",
            contentText = "private fixture preview",
        )
        val notifier = FakeSystemNotificationNotifier()

        createTestSubject(notification = notification, notifier = notifier, logger = logger).execute()

        assertThat(notifier.shownNotifications).containsExactly(notification)
        assertThat(logger.events.any { "Executing system notification command" in it.message }).isEqualTo(true)
        assertThat(logger.events.any { notification.title in it.message || "private fixture preview" in it.message })
            .isEqualTo(false)
    }

    private fun createTestSubject(
        notification: SystemNotification = FakeNotification(),
        logger: TestLogger = TestLogger(),
        featureFlagProvider: FeatureFlagProvider = FeatureFlagProvider { FeatureFlagResult.Enabled },
        notifier: NotificationNotifier<SystemNotification> = FakeSystemNotificationNotifier(),
        isAppInBackground: () -> Boolean = {
            // TODO(#9391): Verify if the app is backgrounded.
            false
        },
    ): DisplaySystemNotificationCommand {
        return DisplaySystemNotificationCommand(
            logger = logger,
            featureFlagProvider = featureFlagProvider,
            notification = notification,
            notifier = notifier,
            isAppInBackground = isAppInBackground,
        )
    }
}
