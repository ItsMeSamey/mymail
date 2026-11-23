package app.smallthings.email.feature.mail.folder.api

import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.piisafe.annotation.PiiSafe

@PiiSafe.HasPii
public data class Folder(
    val id: Long,
    @get:PiiSafe.Mask
    val name: String,
    val type: FolderType,
    val isLocalOnly: Boolean,
)
