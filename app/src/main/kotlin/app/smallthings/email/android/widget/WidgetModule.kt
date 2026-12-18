package app.smallthings.email.android.widget

import app.smallthings.email.android.widget.provider.MessageListWidgetProvider
import app.smallthings.email.android.widget.provider.UnreadWidgetProvider
import app.smallthings.email.compat.feature.widget.message.list.MessageListWidgetManager
import app.smallthings.email.compat.feature.widget.unread.UnreadWidgetUpdater
import app.smallthings.email.feature.widget.message.list.MessageListWidgetReceiver
import org.koin.dsl.module

internal val widgetModule = module {
    single {
        MessageListWidgetManager(get(), get(), listOf(
            MessageListWidgetProvider::class.java, MessageListWidgetReceiver::class.java,
        ))
    }
    single { UnreadWidgetUpdater(get(), UnreadWidgetProvider::class.java) }
}
