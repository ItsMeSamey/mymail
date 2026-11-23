package app.smallthings.email.feature.mail.message

import kotlin.uuid.ExperimentalUuidApi
import app.smallthings.email.core.architecture.model.LegacyEntityIdFactory

/**
 * Factory for creating [MessageId] values.
 */
@OptIn(ExperimentalUuidApi::class)
object LegacyMessageIdFactory : LegacyEntityIdFactory<MessageId>(
    entityByteRepresentation = ByteRepresentation.MESSAGE,
    fromUuid = ::MessageId,
)
