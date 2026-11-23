package app.smallthings.email.feature.mail.message

import kotlin.uuid.Uuid
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import app.smallthings.email.core.architecture.model.BaseUuidIdentifier
import app.smallthings.email.core.architecture.model.UuidIdentifierSerializer

/**
 * Identifies a persisted attachment record across all accounts.
 */
@Serializable(with = AttachmentIdSerializer::class)
class AttachmentId(
    value: Uuid,
) : BaseUuidIdentifier(value)

object AttachmentIdSerializer : KSerializer<AttachmentId> by UuidIdentifierSerializer(AttachmentIdFactory::of)
