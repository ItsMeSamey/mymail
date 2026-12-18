package app.smallthings.email.compat.backend.demo

import app.smallthings.email.feature.mail.folder.FolderType
import kotlinx.serialization.Serializable

@Serializable
internal data class DemoFolder(
    val name: String,
    val type: FolderType,
    val messageServerIds: List<String>,
    val subFolders: DemoFolders? = null,
)
