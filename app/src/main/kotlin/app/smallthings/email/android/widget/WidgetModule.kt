package app.smallthings.email.android.widget

import app.smallthings.email.compat.feature.widget.message.list.MessageListWidgetConfig
import app.smallthings.email.compat.feature.widget.unread.UnreadWidgetConfig
import org.koin.dsl.module

internal val widgetModule = module {
    single<MessageListWidgetConfig> { TbMessageListWidgetConfig() }
    single<UnreadWidgetConfig> { TbUnreadWidgetConfig() }
}
