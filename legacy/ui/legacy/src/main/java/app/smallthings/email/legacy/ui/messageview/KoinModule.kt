package app.smallthings.email.legacy.ui.messageview

import org.koin.core.qualifier.named
import org.koin.dsl.module

val messageViewUiModule = module {
    single { LastSelectedFolderStore() }
    single { ConfirmedMessageExport(get(named("AppCoroutineScope")), get()) }
    factory {
        createMessageViewRecipientFormatter(
            contactNameProvider = get(),
            resources = get(),
            messageListPreferencesManager = get(),
        )
    }
}
