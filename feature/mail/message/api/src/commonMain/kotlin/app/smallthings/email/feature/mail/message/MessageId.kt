package app.smallthings.email.feature.mail.message

import kotlin.uuid.Uuid
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import app.smallthings.email.core.architecture.model.BaseUuidIdentifier
import app.smallthings.email.core.architecture.model.UuidIdentifierSerializer

/**
 * Identifies a local message record across all accounts.
 */
@Serializable(with = MessageIdSerializer::class)
public class MessageId(
    value: Uuid,
) : BaseUuidIdentifier(value)

public object MessageIdSerializer : KSerializer<MessageId> by UuidIdentifierSerializer(MessageIdFactory::of)
