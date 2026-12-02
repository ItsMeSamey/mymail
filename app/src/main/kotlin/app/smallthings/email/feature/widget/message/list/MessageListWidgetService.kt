package app.smallthings.email.feature.widget.message.list

import app.smallthings.email.compat.feature.widget.message.list.MessageListWidgetService as SharedMessageListWidgetService

/** The launcher may still hold a service intent recorded before the provider publishes its update. */
class MessageListWidgetService : SharedMessageListWidgetService() {
    override val defaultMaxRows = SharedMessageListWidgetService.SECONDARY_MAX_ROWS
}
