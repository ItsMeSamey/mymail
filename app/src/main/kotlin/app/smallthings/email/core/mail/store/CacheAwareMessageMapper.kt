package app.smallthings.email.legacy.mailstore

import app.smallthings.email.compat.legacy.mailstore.MessageDetailsAccessor
import app.smallthings.email.compat.legacy.mailstore.MessageMapper

internal class CacheAwareMessageMapper<T>(
    private val cache: MessageListCache,
    private val messageMapper: MessageMapper<T>,
) : MessageMapper<T?> {
    override fun map(message: MessageDetailsAccessor): T? {
        val bits = cache.project(message.id, message.threadRoot, message.folderId, message.messageServerId, message.uidValidity)
        if (bits < 0) return null
        return messageMapper.map(if (bits == 0) message else CacheAwareMessageDetailsAccessor(bits, message))
    }
}

private class CacheAwareMessageDetailsAccessor(
    private val bits: Int,
    private val message: MessageDetailsAccessor,
) : MessageDetailsAccessor by message {
    override val isRead: Boolean get() = bits.overrideAt(0) ?: message.isRead
    override val isStarred: Boolean get() = bits.overrideAt(1) ?: message.isStarred
    override val isAnswered: Boolean get() = bits.overrideAt(2) ?: message.isAnswered
    override val isForwarded: Boolean get() = bits.overrideAt(3) ?: message.isForwarded
}
