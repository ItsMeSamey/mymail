package app.smallthings.email.compat.legacy.mailstore.domain

import app.smallthings.email.compat.legacy.mailstore.MessageStoreManager
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.account.AccountId

class GetFolderIdsForTypeUseCase(
    private val messageStoreManager: MessageStoreManager,
) {
    operator fun invoke(
        accountUuid: AccountId,
        folderType: FolderType,
    ): List<Long?> {
        return messageStoreManager.getMessageStore(accountUuid)
            .getFolders(true) { folderDetails ->
                if (folderDetails.type == folderType) {
                    folderDetails.id
                } else {
                    null
                }
            }
    }
}
