package app.smallthings.email.compat.legacy.ui.folder

import app.smallthings.email.feature.mail.folder.display.MailDisplayFolder
import kotlinx.coroutines.flow.Flow
import app.smallthings.email.feature.account.AccountId

interface DisplayFolderRepository {
    fun getDisplayFoldersFlow(accountId: AccountId, includeHiddenFolders: Boolean = false): Flow<List<MailDisplayFolder>>
}
