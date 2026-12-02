package app.smallthings.email.android.widget

import app.smallthings.email.compat.feature.widget.message.list.MessageListWidgetConfig
import app.smallthings.email.android.widget.provider.MessageListWidgetProvider
import app.smallthings.email.feature.widget.message.list.MessageListWidgetReceiver

class TbMessageListWidgetConfig : MessageListWidgetConfig {
    override val providerClasses = listOf(
        MessageListWidgetProvider::class.java,
        MessageListWidgetReceiver::class.java,
    )
}
