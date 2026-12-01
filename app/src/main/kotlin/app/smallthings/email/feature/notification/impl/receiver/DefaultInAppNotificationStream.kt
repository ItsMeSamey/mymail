package app.smallthings.email.feature.notification.impl.receiver

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import app.smallthings.email.feature.notification.api.content.InAppNotification
import app.smallthings.email.feature.notification.api.receiver.InAppNotificationStream
import app.smallthings.email.feature.notification.impl.DefaultNotificationRegistry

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
