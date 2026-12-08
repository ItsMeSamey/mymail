package app.smallthings.email.feature.navigation.drawer.dropdown.domain

import kotlinx.coroutines.flow.Flow
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.FolderRole
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.DisplayAccount
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.DisplayFolder
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.UnifiedDisplayFolder

internal interface DomainContract {

    interface UseCase {
        fun interface GetDisplayAccounts {
            operator fun invoke(): Flow<List<DisplayAccount>>
        }

        fun interface GetDisplayFoldersForAccount {
            operator fun invoke(accountId: AccountId): Flow<List<DisplayFolder>>
        }
    }

    interface UnifiedFolderRepository {
        fun getUnifiedDisplayFolderFlow(role: FolderRole): Flow<UnifiedDisplayFolder>
    }
}
