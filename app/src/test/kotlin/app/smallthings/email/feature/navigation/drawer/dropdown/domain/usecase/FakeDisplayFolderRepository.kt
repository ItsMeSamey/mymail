package app.smallthings.email.feature.navigation.drawer.dropdown.domain.usecase

import app.smallthings.email.feature.mail.folder.display.MailDisplayFolder
import app.smallthings.email.compat.legacy.ui.folder.DisplayFolderRepository
import kotlinx.coroutines.flow.Flow
import app.smallthings.email.feature.account.AccountId

internal class FakeDisplayFolderRepository(
    private val foldersFlow: Flow<List<MailDisplayFolder>>,
) : DisplayFolderRepository {
    override fun getDisplayFoldersFlow(
        accountId: AccountId,
        includeHiddenFolders: Boolean,
    ): Flow<List<MailDisplayFolder>> {
        check(!includeHiddenFolders)
        return foldersFlow
    }
}
