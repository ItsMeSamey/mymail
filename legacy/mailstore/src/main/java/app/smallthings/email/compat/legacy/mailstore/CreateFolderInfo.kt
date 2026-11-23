package app.smallthings.email.compat.legacy.mailstore

import app.smallthings.email.legacy.mail.FolderType

data class CreateFolderInfo(
    val serverId: String,
    val name: String,
    val type: FolderType,
    val settings: FolderSettings,
)
