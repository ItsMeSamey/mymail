package app.smallthings.email.feature.mail.message

import kotlin.uuid.Uuid
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import app.smallthings.email.core.architecture.model.BaseUuidIdentifier
import app.smallthings.email.core.architecture.model.UuidIdentifierSerializer

/**
 * Identifies an account-scoped conversation across mail folders.
 */
@Serializable(with = ThreadIdSerializer::class)
class ThreadId(
    value: Uuid,
) : BaseUuidIdentifier(value)

object ThreadIdSerializer : KSerializer<ThreadId> by UuidIdentifierSerializer(ThreadIdFactory::of)
