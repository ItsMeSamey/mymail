package app.smallthings.email.legacy.ui.messageview

import org.koin.dsl.module

val messageViewUiModule = module {
    single { LastSelectedFolderStore() }
    factory {
        createMessageViewRecipientFormatter(
            contactNameProvider = get(),
            resources = get(),
            messageListPreferencesManager = get(),
        )
    }
}
