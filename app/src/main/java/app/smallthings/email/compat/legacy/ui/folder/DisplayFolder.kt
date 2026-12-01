package app.smallthings.email.compat.legacy.ui.folder

import app.smallthings.email.feature.mail.folder.api.Folder
import app.smallthings.email.feature.mail.folder.api.FolderPathDelimiter
import app.smallthings.email.piisafe.annotation.PiiSafe

@PiiSafe.HasPii
data class DisplayFolder(
    val folder: Folder,
    val isInTopGroup: Boolean,
    val unreadMessageCount: Int,
    val starredMessageCount: Int,
    val pathDelimiter: FolderPathDelimiter,
)
