package app.smallthings.email.feature.notification.impl.receiver

import app.smallthings.email.feature.notification.api.content.InAppNotification
import app.smallthings.email.feature.notification.api.content.SystemNotification
import app.smallthings.email.feature.notification.api.receiver.InAppNotificationStream
import app.smallthings.email.feature.notification.api.receiver.NotificationNotifier
import app.smallthings.email.feature.notification.api.receiver.SystemNotificationStream
import app.smallthings.email.feature.notification.impl.DefaultNotificationRegistry
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

class DefaultInAppNotificationStream(
    registry: DefaultNotificationRegistry,
    mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
) : InAppNotificationStream {
    private val scope: CoroutineScope = CoroutineScope(mainDispatcher)
    override val notifications: StateFlow<Set<InAppNotification>> = registry
        .registrar
        .map { registrar ->
            registrar
                .values
                .filterIsInstance<InAppNotification>()
                .toSet()
        }
        .stateIn(scope = scope, started = SharingStarted.Eagerly, emptySet())
}

class DefaultSystemNotificationStream(
    registry: DefaultNotificationRegistry,
    mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
) : SystemNotificationStream {
    private val scope: CoroutineScope = CoroutineScope(mainDispatcher)
    override val notifications: StateFlow<Set<SystemNotification>> = registry
        .registrar
        .map { registrar ->
            registrar
                .values
                .filterIsInstance<SystemNotification>()
                .toSet()
        }
        .stateIn(scope = scope, started = SharingStarted.Eagerly, emptySet())
}

/**
 * This notifier is responsible for taking a [SystemNotification] data object and
 * presenting it to the user in a suitable way.
 *
 * **Note:** The current implementation is a placeholder and needs to be completed
 * as part of GitHub Issue #9245.
 */
internal interface SystemNotificationNotifier : NotificationNotifier<SystemNotification>
