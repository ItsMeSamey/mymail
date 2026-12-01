package app.smallthings.email.compat.legacy.mailstore.domain

import app.smallthings.email.compat.legacy.mailstore.MessageStoreManager
import app.smallthings.email.feature.account.AccountId

class SetPushForFolderUseCase(
    private val messageStoreManager: MessageStoreManager,
) {
    operator fun invoke(accountUuid: AccountId, folderId: Long, enabled: Boolean) {
        messageStoreManager.getMessageStore(accountUuid).setPushEnabled(folderId, enabled)
    }
}
