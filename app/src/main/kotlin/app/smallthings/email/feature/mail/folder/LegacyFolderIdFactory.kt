package app.smallthings.email.feature.mail.folder

import kotlin.uuid.ExperimentalUuidApi
import app.smallthings.email.core.architecture.model.LegacyEntityIdFactory

/**
 * Factory for creating [FolderId] values.
 */
@OptIn(ExperimentalUuidApi::class)
public object LegacyFolderIdFactory : LegacyEntityIdFactory<FolderId>(
    entityByteRepresentation = ByteRepresentation.FOLDERS,
    fromUuid = ::FolderId,
)
