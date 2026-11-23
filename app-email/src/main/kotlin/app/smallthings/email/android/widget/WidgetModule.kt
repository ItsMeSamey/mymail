package app.smallthings.email.android.widget

import app.smallthings.email.compat.feature.widget.message.list.MessageListWidgetConfig
import app.smallthings.email.compat.feature.widget.unread.UnreadWidgetConfig
import app.smallthings.email.feature.widget.message.list.featureWidgetMessageListModule
import org.koin.dsl.module

internal val widgetModule = module {
    includes(featureWidgetMessageListModule)

    single<MessageListWidgetConfig> { TbMessageListWidgetConfig() }
    single<UnreadWidgetConfig> { TbUnreadWidgetConfig() }
}
