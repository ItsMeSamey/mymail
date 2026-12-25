package app.smallthings.email.feature.notification.impl.receiver

import app.cash.turbine.test
import app.smallthings.email.feature.notification.api.NotificationId
import app.smallthings.email.feature.notification.api.NotificationRegistry
import app.smallthings.email.feature.notification.api.content.Notification
import app.smallthings.email.feature.notification.impl.DefaultNotificationRegistry
import app.smallthings.email.feature.notification.testing.fake.FakeInAppOnlyNotification
import app.smallthings.email.feature.notification.testing.fake.FakeNotification
import app.smallthings.email.feature.notification.testing.fake.FakeNotificationRegistry
import app.smallthings.email.feature.notification.testing.fake.FakeSystemOnlyNotification
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import kotlin.test.Test
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import net.thunderbird.components.core.logging.testing.TestLogger

class DefaultInAppNotificationStreamTest {

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `notifications should only emit InAppNotification instances`() = runTest {
        // Arrange
        val registry = DefaultNotificationRegistry(dispatcher = UnconfinedTestDispatcher())
        val testSubject = DefaultInAppNotificationStream(registry, mainDispatcher = UnconfinedTestDispatcher())
        val inAppNotification = FakeInAppOnlyNotification()
        val systemNotification = FakeSystemOnlyNotification()
        val inAppAndSystemNotification = FakeNotification()

        testSubject.notifications.test {
            // Assert initial state
            assertThat(awaitItem()).isEmpty()

            // Act
            registry.register(systemNotification)

            // Assert
            expectNoEvents()

            // Act
            registry.register(inAppNotification)

            // Assert
            assertThat(awaitItem()).isEqualTo(setOf(inAppNotification))

            // Act
            registry.register(inAppAndSystemNotification)

            // Assert
            assertThat(awaitItem()).isEqualTo(setOf(inAppNotification, inAppAndSystemNotification))

            // Act
            registry.unregister(inAppNotification)

            // Assert
            assertThat(awaitItem()).isEqualTo(setOf(inAppAndSystemNotification))

            // Act
            registry.unregister(inAppAndSystemNotification)

            // Assert
            assertThat(awaitItem()).isEmpty()
        }
    }
}

class DefaultSystemNotificationStreamTest {

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `notifications should only emit SystemNotification instances`() = runTest {
        // Arrange
        val registry = DefaultNotificationRegistry(dispatcher = UnconfinedTestDispatcher())
        val testSubject = DefaultSystemNotificationStream(registry, mainDispatcher = UnconfinedTestDispatcher())
        val inAppNotification = FakeInAppOnlyNotification()
        val systemNotification = FakeSystemOnlyNotification()
        val inAppAndSystemNotification = FakeNotification()

        testSubject.notifications.test {
            // Assert initial state
            assertThat(awaitItem()).isEmpty()

            // Act
            registry.register(inAppNotification)

            // Assert
            expectNoEvents()

            // Act
            registry.register(systemNotification)

            // Assert
            assertThat(awaitItem()).isEqualTo(setOf(systemNotification))

            // Act
            registry.register(inAppAndSystemNotification)

            // Assert
            assertThat(awaitItem()).isEqualTo(setOf(systemNotification, inAppAndSystemNotification))

            // Act
            registry.unregister(systemNotification)

            // Assert
            assertThat(awaitItem()).isEqualTo(setOf(inAppAndSystemNotification))

            // Act
            registry.unregister(inAppAndSystemNotification)

            // Assert
            assertThat(awaitItem()).isEmpty()
        }
    }
}

class InAppNotificationNotifierTest {
    @Test
    fun `show should not register notification when it is already present in NotificationRegistry`() = runTest {
        // Arrange
        val expectedNotificationId = NotificationId(value = 1)
        val notification = FakeInAppOnlyNotification()
        val registrar = mapOf(expectedNotificationId to notification)
        val registry = FakeNotificationRegistry(initialRegistrar = registrar)
        val testSubject = createTestSubject(registry)

        // Act
        val actual = testSubject.show(notification)

        // Assert
        assertThat(registry.registeredNotifications).isEmpty()
        assertThat(actual).isEqualTo(expectedNotificationId)
    }

    @Test
    fun `show should register notification when it is not present in NotificationRegistry`() = runTest {
        // Arrange
        val notification = FakeInAppOnlyNotification()
        val registrarInitialSize = 100
        val registrar = buildMap<NotificationId, Notification> {
            repeat(times = registrarInitialSize) { index ->
                put(NotificationId(index), FakeInAppOnlyNotification(title = "fake title $index"))
            }
        }
        val registry = FakeNotificationRegistry(
            initialRegistrar = registrar,
            useRandomIdForRegistering = false,
        )
        val testSubject = createTestSubject(registry)

        // Act
        val id = testSubject.show(notification)

        // Assert
        assertThat(registry.registeredNotifications).containsExactly(notification)
        assertThat(id)
            .isEqualTo(NotificationId(registrarInitialSize + 1))
    }

    private fun createTestSubject(
        registry: NotificationRegistry = FakeNotificationRegistry(),
    ): InAppNotificationNotifier {
        return InAppNotificationNotifier(
            logger = TestLogger(),
            notificationRegistry = registry,
        )
    }
}
