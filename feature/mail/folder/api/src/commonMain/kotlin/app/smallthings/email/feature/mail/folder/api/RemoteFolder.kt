package app.smallthings.email.feature.mail.folder.api

import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.piisafe.annotation.PiiSafe

@PiiSafe.HasPii
public data class RemoteFolder(
    val id: Long,
    @get:PiiSafe.Mask
    val serverId: String,
    @get:PiiSafe.Mask
    val name: String,
    val type: FolderType,
)
