package app.smallthings.email.legacy.ui.messagelist

import app.smallthings.email.android.BuildConfig
import app.smallthings.email.legacy.ui.messagelist.debug.AuthDebugActions
import app.smallthings.email.feature.navigation.drawer.dropdown.navigationDropDownDrawerModule
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module

val messageListUiModule = module {
    includes(navigationDropDownDrawerModule)

    viewModel { MessageListViewModel(messageListLiveDataFactory = get(), logger = get()) }
    factory {
        DefaultFolderProvider(
            accountManager = get(),
            outboxFolderManager = get(),
        )
    }
    factory {
        MessageListLoader(
            accountManager = get(),
            localStoreProvider = get(),
            messageListRepository = get(),
            messageHelper = get(),
            messageListPreferencesManager = get(),
            outboxFolderManager = get(),
            contactLetterBitmapCreator = get(),
        )
    }
    factory {
        MessageListLiveDataFactory(
            messageListLoader = get(),
            accountManager = get(),
            messageListRepository = get(),
        )
    }
    if (BuildConfig.FEATURE_DEBUG) {
        factory {
            AuthDebugActions(
                accountManager = get(),
                oAuth2TokenProviderFactory = get(),
            )
        }
    }
    single { SortTypeToastProvider() }
}
