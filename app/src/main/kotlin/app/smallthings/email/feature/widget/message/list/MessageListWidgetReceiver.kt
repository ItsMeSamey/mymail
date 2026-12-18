package app.smallthings.email.feature.widget.message.list

import app.smallthings.email.compat.feature.widget.message.list.BaseMessageListWidgetProvider
import app.smallthings.email.compat.feature.widget.message.list.MessageListWidgetService

/** Keep the receiver component used by already pinned widgets. */
class MessageListWidgetReceiver : BaseMessageListWidgetProvider() {
    override val maxRows = MessageListWidgetService.SECONDARY_MAX_ROWS
}
