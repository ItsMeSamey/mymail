package app.smallthings.email.compat.legacy.mailstore

import app.smallthings.email.backend.FolderRoleBackend
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.feature.mail.folder.FolderType

object FolderTypeMapper {
    private val FolderType.bit get() = 1 shl (nativeRole - 1)

    fun folderTypeOf(account: LegacyAccount, folderId: Long): FolderType =
        FolderRoleBackend.assignedType(matches(account, folderId), forTitle = false)

    internal fun titleTypeOf(account: LegacyAccount, folderId: Long, isOutbox: Boolean): FolderType {
        val local = if (isOutbox) FolderType.OUTBOX.bit else 0
        return FolderRoleBackend.assignedType(matches(account, folderId) or local, forTitle = true)
    }

    private fun matches(account: LegacyAccount, id: Long): Int {
        var mask = 0
        if (id == account.inboxFolderId) mask = mask or FolderType.INBOX.bit
        if (id == account.archiveFolderId) mask = mask or FolderType.ARCHIVE.bit
        if (id == account.draftsFolderId) mask = mask or FolderType.DRAFTS.bit
        if (id == account.sentFolderId) mask = mask or FolderType.SENT.bit
        if (id == account.spamFolderId) mask = mask or FolderType.SPAM.bit
        if (id == account.trashFolderId) mask = mask or FolderType.TRASH.bit
        return mask
    }
}
