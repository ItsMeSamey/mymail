package app.smallthings.email.app.common.feature.mail.message.mapper

import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.feature.mail.message.Message
import app.smallthings.email.feature.mail.message.MessageDownloadState
import app.smallthings.email.feature.mail.message.MessageFlag
import app.smallthings.email.feature.mail.message.mapper.MessageDataMapper
import app.smallthings.email.legacy.mail.Message as LegacyMessage
import app.smallthings.email.legacy.mail.internet.MessageExtractor
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import net.thunderbird.components.core.logging.Logger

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

/** Immutable native policy; per-message mapping needs only the host flag mask. */
internal object DomainProjection {
    private val wire = MessageExtractor.domainProjection().also { check(it.length > 20) }
    private val standard = arrayOf<MessageFlag>(
        MessageFlag.Read, MessageFlag.Starred, MessageFlag.Answered, MessageFlag.Forwarded,
        MessageFlag.Draft, MessageFlag.Deleted,
    )
    private val slots = List(13) { i ->
        val flag = Flag.entries[wire[6 + i].code]
        (1 shl flag.ordinal) to (standard.getOrNull(i) ?: MessageFlag.CustomFlag(flag.name))
    }
    val previewUnits = wire[19].code
    val modeledHeaders = wire.substring(20).split('\n').toHashSet()

    fun download(bits: Int): MessageDownloadState {
        val full = (bits ushr wire[0].code) and 1
        val partial = (bits ushr wire[1].code) and 1
        return MessageDownloadState.entries[wire[2 + full + (partial shl 1)].code]
    }

    fun flags(bits: Int): Set<MessageFlag> = buildSet {
        for ((mask, flag) in slots) if (bits and mask != 0) add(flag)
    }
}
