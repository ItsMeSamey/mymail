package app.smallthings.email.compat.feature.widget.message.list

import org.koin.dsl.module

val messageListWidgetModule = module {
    single { MessageListWidgetManager(context = get(), messageListRepository = get(), config = get()) }
    factory {
        MessageListLoader(
            accountManager = get(),
            messageListRepository = get(),
            messageHelper = get(),
            messageListPreferencesManager = get(),
            outboxFolderManager = get(),
        )
    }
}
