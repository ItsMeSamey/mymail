package app.smallthings.email.legacy.mail.folders

import app.smallthings.email.legacy.mail.FolderType

data class RemoteFolder(
    val serverId: FolderServerId,
    val displayName: String,
    val type: FolderType,
)
