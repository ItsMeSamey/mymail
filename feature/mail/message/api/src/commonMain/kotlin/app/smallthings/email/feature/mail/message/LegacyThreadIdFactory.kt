package app.smallthings.email.feature.mail.message

import kotlin.uuid.ExperimentalUuidApi
import app.smallthings.email.core.architecture.model.LegacyEntityIdFactory

/**
 * Factory for creating [ThreadId] values.
 */
@OptIn(ExperimentalUuidApi::class)
object LegacyThreadIdFactory : LegacyEntityIdFactory<ThreadId>(
    entityByteRepresentation = ByteRepresentation.THREADS,
    fromUuid = ::ThreadId,
)
