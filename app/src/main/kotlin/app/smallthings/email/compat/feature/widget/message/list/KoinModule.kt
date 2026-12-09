package app.smallthings.email.compat.feature.widget.message.list

import org.koin.dsl.module

val messageListWidgetModule = module {
    factory {
        MessageListLoader(
            accountManager = get(),
            messageListRepository = get(),
            messageHelper = get(),
            outboxFolderManager = get(),
        )
    }
}
