package app.smallthings.email.legacy

import app.smallthings.email.compat.legacy.message.controller.MessagingListener

interface MessagingListenerProvider {
    val listeners: List<MessagingListener>
}

class DefaultMessagingListenerProvider(
    override val listeners: List<MessagingListener>,
) : MessagingListenerProvider
