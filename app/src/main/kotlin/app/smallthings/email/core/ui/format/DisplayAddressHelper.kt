package app.smallthings.email.legacy.ui.helper

import app.smallthings.email.core.android.account.LegacyAccount

object DisplayAddressHelper {
    fun shouldShowRecipients(
        account: LegacyAccount,
        folderId: Long,
        isInOutbox: Boolean,
    ): Boolean {
        return when (folderId) {
            account.inboxFolderId -> false
            account.archiveFolderId -> false
            account.spamFolderId -> false
            account.trashFolderId -> false
            account.sentFolderId -> true
            account.draftsFolderId -> true
            else -> isInOutbox
        }
    }
}
