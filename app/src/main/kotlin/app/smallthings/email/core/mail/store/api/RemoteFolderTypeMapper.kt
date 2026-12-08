package app.smallthings.email.compat.legacy.mailstore

import app.smallthings.email.feature.mail.folder.FolderType

object RemoteFolderTypeMapper {
    // The local sending queue is the only supported Outbox.
    fun FolderType.toFolderType(): FolderType = if (this == FolderType.OUTBOX) FolderType.REGULAR else this
}
