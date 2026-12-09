package app.smallthings.email.legacy.mail.folders

import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.mail.folder.api.FolderServerId

data class RemoteFolder(
    val serverId: FolderServerId,
    val displayName: String,
    val type: FolderType,
)
