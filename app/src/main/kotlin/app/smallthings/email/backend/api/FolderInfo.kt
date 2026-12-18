package app.smallthings.email.legacy.backend.api

import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.mail.folder.api.FolderPathDelimiter

data class FolderInfo(
    val serverId: String,
    val name: String,
    val type: FolderType,
    val folderPathDelimiter: FolderPathDelimiter? = null,
    val fallbackInbox: Boolean = false,
)
