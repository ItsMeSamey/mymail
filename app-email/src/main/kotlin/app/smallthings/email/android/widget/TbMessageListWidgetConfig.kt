package app.smallthings.email.android.widget

import app.smallthings.email.compat.feature.widget.message.list.MessageListWidgetConfig
import app.smallthings.email.android.widget.provider.MessageListWidgetProvider

class TbMessageListWidgetConfig : MessageListWidgetConfig {
    override val providerClass = MessageListWidgetProvider::class.java
}
