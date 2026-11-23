package app.smallthings.email.compat.legacy.ui.folder

import kotlinx.coroutines.flow.Flow
import app.smallthings.email.feature.account.AccountId

interface DisplayFolderRepository {

    fun getDisplayFoldersFlow(accountId: AccountId, includeHiddenFolders: Boolean): Flow<List<DisplayFolder>>

    fun getDisplayFoldersFlow(accountId: AccountId): Flow<List<DisplayFolder>>
}
