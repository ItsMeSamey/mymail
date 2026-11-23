package app.smallthings.email.feature.mail.folder

import kotlin.uuid.ExperimentalUuidApi
import app.smallthings.email.core.architecture.model.BaseUuidIdentifierFactory

/**
 * Factory for creating [FolderId] values.
 */
@OptIn(ExperimentalUuidApi::class)
public object FolderIdFactory : BaseUuidIdentifierFactory<FolderId>(::FolderId)
