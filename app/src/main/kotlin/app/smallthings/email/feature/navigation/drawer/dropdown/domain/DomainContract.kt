package app.smallthings.email.feature.navigation.drawer.dropdown.domain

import kotlinx.coroutines.flow.Flow
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.FolderRole
import app.smallthings.email.feature.navigation.drawer.api.NavigationDrawerExternalContract.DrawerConfig
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.DisplayAccount
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.DisplayFolder
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.DisplayTreeFolder
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.UnifiedDisplayFolder

internal interface DomainContract {

    interface UseCase {
        fun interface GetDrawerConfig {
            operator fun invoke(): Flow<DrawerConfig>
        }

        fun interface SaveDrawerConfig {
            operator fun invoke(drawerConfig: DrawerConfig): Flow<Unit>
        }

        fun interface GetDisplayAccounts {
            operator fun invoke(): Flow<List<DisplayAccount>>
        }

        fun interface GetDisplayFoldersForAccount {
            operator fun invoke(accountId: AccountId): Flow<List<DisplayFolder>>
        }

        fun interface GetDisplayTreeFolder {
            operator fun invoke(folders: List<DisplayFolder>, maxDepth: Int): DisplayTreeFolder
        }
    }

    interface UnifiedFolderRepository {
        fun getUnifiedDisplayFolderFlow(role: FolderRole): Flow<UnifiedDisplayFolder>
    }
}
