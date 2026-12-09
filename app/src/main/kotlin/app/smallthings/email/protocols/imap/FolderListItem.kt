package app.smallthings.email.legacy.mail.store.imap

import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.mail.folder.api.FolderPathDelimiter

data class FolderListItem(
    val serverId: String,
    val name: String,
    val type: FolderType,
    val folderPathDelimiter: FolderPathDelimiter? = null,
)
