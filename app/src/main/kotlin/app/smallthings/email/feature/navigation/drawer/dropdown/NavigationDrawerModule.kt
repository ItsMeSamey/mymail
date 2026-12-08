package app.smallthings.email.feature.navigation.drawer.dropdown

import app.smallthings.email.feature.navigation.drawer.dropdown.data.UnifiedFolderRepository
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.DomainContract
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.DomainContract.UseCase
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.usecase.GetDisplayAccounts
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.usecase.GetDisplayFoldersForAccount
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.usecase.GetDisplayTreeFolder
import app.smallthings.email.feature.navigation.drawer.dropdown.ui.DrawerViewModel
import org.koin.core.module.Module
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module

val navigationDropDownDrawerModule: Module = module {

    single<DomainContract.UnifiedFolderRepository> {
        UnifiedFolderRepository(
            messageCountsProvider = get(),
        )
    }

    single<UseCase.GetDisplayAccounts> {
        GetDisplayAccounts(
            accountManager = get(),
            messageCountsProvider = get(),
            messageListRepository = get(),
            notificationStream = get(),
            featureFlagProvider = get(),
            avatarMapper = get(),
        )
    }

    single<UseCase.GetDisplayFoldersForAccount> {
        GetDisplayFoldersForAccount(
            displayFolderRepository = get(),
            unifiedFolderRepository = get(),
        )
    }

    single<UseCase.GetDisplayTreeFolder> {
        GetDisplayTreeFolder(
            logger = get(),
        )
    }

    viewModel {
        DrawerViewModel(
            getDisplayAccounts = get(),
            getDisplayFoldersForAccount = get(),
            getDisplayTreeFolder = get(),
        )
    }
}
