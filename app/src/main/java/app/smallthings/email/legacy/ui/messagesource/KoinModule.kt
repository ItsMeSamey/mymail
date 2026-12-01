package app.smallthings.email.legacy.ui.messagesource

import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module

val messageSourceModule = module {
    viewModel { MessageHeadersViewModel(messageRepository = get()) }
}
