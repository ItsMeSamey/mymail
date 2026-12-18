package app.smallthings.email.app.common.feature.mail.message.mapper

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.feature.mail.message.Message
import app.smallthings.email.feature.mail.message.mapper.MessageDataMapper
import app.smallthings.email.legacy.mail.Message as LegacyMessage

internal class DefaultMessageDataMapper(
    logger: Logger,
    attachmentResolver: AttachmentResolver,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : MessageDataMapper<LegacyMessage> {
    private val legacyToDomainMessageMapper = LegacyToDomainMessageMapper(
        logger = logger,
        attachmentResolver = attachmentResolver,
        ioDispatcher = ioDispatcher,
    )

    override suspend fun toDomain(dto: LegacyMessage): Message = legacyToDomainMessageMapper.map(dto)

    internal companion object {
        const val LOG_ID = "[mapper][message <-> legacy message]"
    }
}
