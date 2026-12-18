package app.smallthings.email.compat.legacy.mailstore

import app.smallthings.email.feature.mail.folder.FolderType

data class CreateFolderInfo(
    val serverId: String,
    val name: String,
    val type: FolderType,
    val settings: FolderSettings,
)
