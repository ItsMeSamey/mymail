package app.smallthings.email.compat.legacy.mailstore.folder.extension

import app.smallthings.email.compat.legacy.mailstore.FolderDetailsAccessor
import app.smallthings.email.compat.legacy.mailstore.FolderTypeMapper
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.feature.mail.folder.FolderType

internal fun FolderDetailsAccessor.getFolderType(account: LegacyAccount, outboxFolderId: Long): FolderType =
    if (id == outboxFolderId) {
        FolderType.OUTBOX
    } else {
        FolderTypeMapper.folderTypeOf(account, id)
    }
