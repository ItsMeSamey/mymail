package app.smallthings.email.feature.navigation.drawer.dropdown.domain.usecase

import app.smallthings.email.compat.legacy.ui.folder.DisplayFolder
import app.smallthings.email.compat.legacy.ui.folder.DisplayFolderRepository
import kotlinx.coroutines.flow.Flow
import app.smallthings.email.feature.account.AccountId

internal class FakeDisplayFolderRepository(
    private val foldersFlow: Flow<List<DisplayFolder>>,
) : DisplayFolderRepository {
    override fun getDisplayFoldersFlow(
        accountId: AccountId,
        includeHiddenFolders: Boolean,
    ): Flow<List<DisplayFolder>> {
        TODO("Not yet implemented")
    }

    override fun getDisplayFoldersFlow(accountId: AccountId): Flow<List<DisplayFolder>> {
        return foldersFlow
    }
}
