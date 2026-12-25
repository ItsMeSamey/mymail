package app.smallthings.email.feature.notification.testing.fake

import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.notification.api.NotificationChannel
import app.smallthings.email.feature.notification.api.NotificationId
import app.smallthings.email.feature.notification.api.NotificationManager
import app.smallthings.email.feature.notification.api.NotificationRegistry
import app.smallthings.email.feature.notification.api.NotificationSeverity
import app.smallthings.email.feature.notification.api.command.outcome.NotificationCommandOutcome
import app.smallthings.email.feature.notification.api.content.AppNotification
import app.smallthings.email.feature.notification.api.content.InAppNotification
import app.smallthings.email.feature.notification.api.content.Notification
import app.smallthings.email.feature.notification.api.content.SystemNotification
import app.smallthings.email.feature.notification.api.ui.action.NotificationAction
import app.smallthings.email.feature.notification.api.ui.icon.NotificationIcon
import app.smallthings.email.feature.notification.api.ui.style.InAppNotificationStyle
import app.smallthings.email.feature.notification.testing.fake.icon.EMPTY_SYSTEM_NOTIFICATION_ICON
import kotlin.random.Random
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update

data class FakeInAppOnlyNotification(
    override val accountId: AccountId? = null,
    override val title: String = "fake title",
    override val contentText: String? = "fake content",
    override val severity: NotificationSeverity = NotificationSeverity.Information,
    override val icon: NotificationIcon = NotificationIcon(
        inAppNotificationIcon = 1,
    ),
    override val inAppNotificationStyle: InAppNotificationStyle = InAppNotificationStyle.Undefined,
    override val actions: Set<NotificationAction> = setOf(),
) : AppNotification(), InAppNotification

data class FakeNotification(
    override val accountId: AccountId? = null,
    override val title: String = "fake title",
    override val contentText: String? = "fake content",
    override val severity: NotificationSeverity = NotificationSeverity.Information,
    override val icon: NotificationIcon = NotificationIcon(
        systemNotificationIcon = EMPTY_SYSTEM_NOTIFICATION_ICON,
        inAppNotificationIcon = 1,
    ),
    override val channel: NotificationChannel = NotificationChannel.Messages(
        accountId = AccountIdFactory.create(),
        suffix = "",
    ),
) : AppNotification(), SystemNotification, InAppNotification

open class FakeNotificationManager(
    private val emitOnSend: (notification: Notification) -> NotificationCommandOutcome<Notification>,
    private val emitOnDismissNotification: (notification: Notification) -> NotificationCommandOutcome<Notification>,
    private val emitOnDismissId: (id: NotificationId) -> NotificationCommandOutcome<Notification>,
) : NotificationManager {
    override fun send(notification: Notification): Flow<NotificationCommandOutcome<Notification>> = flow {
        emit(emitOnSend(notification))
    }

    override fun dismiss(id: NotificationId): Flow<NotificationCommandOutcome<Notification>> = flow {
        emit(emitOnDismissId(id))
    }

    override fun dismiss(notification: Notification): Flow<NotificationCommandOutcome<Notification>> =
        flow {
            emit(emitOnDismissNotification(notification))
        }
}

open class FakeNotificationRegistry(
    initialRegistrar: Map<NotificationId, Notification> = mutableMapOf(),
    private val useRandomIdForRegistering: Boolean = true,
) : NotificationRegistry {
    private val internalRegistrar = MutableStateFlow(initialRegistrar)
    val registeredNotifications = mutableListOf<Notification>()
    val unregisteredNotificationIds = mutableListOf<NotificationId>()
    val unregisteredNotifications = mutableListOf<Notification>()

    override fun get(notificationId: NotificationId): Notification? = internalRegistrar.value[notificationId]

    open fun getValue(notificationId: NotificationId): Notification = internalRegistrar.value.getValue(notificationId)

    override fun get(notification: Notification): NotificationId? = internalRegistrar.value
        .firstNotNullOfOrNull {
            it.takeIf { it.value == notification }?.key
        }

    open fun getValue(notification: Notification): NotificationId = internalRegistrar.value
        .firstNotNullOf {
            it.takeIf { it.value == notification }?.key
        }

    override suspend fun register(notification: Notification): NotificationId {
        registeredNotifications += notification
        val id = NotificationId(
            value = if (useRandomIdForRegistering) Random.nextInt() else internalRegistrar.value.size + 1,
        )
        internalRegistrar.update { it + (id to notification) }
        return id
    }

    override fun unregister(notificationId: NotificationId) {
        unregisteredNotificationIds += notificationId
        internalRegistrar.update { current -> current - notificationId }
    }

    override fun unregister(notification: Notification) {
        unregisteredNotifications += notification
        internalRegistrar.update { current -> current.filterValues { it != notification } }
    }

    override fun contains(notification: Notification): Boolean = internalRegistrar.value.values.contains(notification)

    override fun contains(notificationId: NotificationId): Boolean = internalRegistrar.value.containsKey(notificationId)
}

data class FakeSystemOnlyNotification(
    override val accountId: AccountId? = null,
    override val title: String = "fake title",
    override val contentText: String? = "fake content",
    override val severity: NotificationSeverity = NotificationSeverity.Information,
    override val icon: NotificationIcon = NotificationIcon(
        systemNotificationIcon = EMPTY_SYSTEM_NOTIFICATION_ICON,
    ),
    override val channel: NotificationChannel = NotificationChannel.Messages(
        accountId = AccountIdFactory.create(),
        suffix = "",
    ),
) : AppNotification(), SystemNotification
