package app.smallthings.email.legacy.ui.managefolders

import org.koin.core.module.dsl.viewModel
import org.koin.core.qualifier.named
import org.koin.dsl.module

val manageFoldersUiModule = module {
    viewModel { ManageFoldersViewModel(folderRepository = get()) }
    single {
        FolderSettingsWriter(
            repository = get(),
            stores = get(),
            appScope = get(named("AppCoroutineScope")),
        )
    }
    viewModel {
        FolderSettingsViewModel(
            folderSettingsWriter = get(),
            messagingController = get(),
        )
    }
}
