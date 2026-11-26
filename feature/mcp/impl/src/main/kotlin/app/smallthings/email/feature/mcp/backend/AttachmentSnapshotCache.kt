package app.smallthings.email.feature.mcp.backend

import android.os.SystemClock
import java.nio.file.attribute.FileTime

internal data class AttachmentSnapshotLocator(val message: MailKey, val version: String, val index: Int)

internal sealed interface AttachmentPayloadRevision {
    data class File(val fileKey: Any, val encodedSize: Long, val modifiedAt: FileTime) : AttachmentPayloadRevision
    data class Memory(val encodedDigest: String) : AttachmentPayloadRevision
}

internal data class AttachmentSnapshotKey(
    val locator: AttachmentSnapshotLocator,
    val partId: Long?,
    val metadata: MailAttachment,
    val encoding: String,
    val payloadRevision: AttachmentPayloadRevision,
)

internal class AttachmentSnapshot(private val metadata: MailAttachment, private val bytes: ByteArray) {
    fun page(offset: Int, limit: Int): DecodedAttachmentPage {
        if (offset !in 0..bytes.size) throw MailBackendException("invalid_attachment_offset")
        val end = minOf(offset + limit, bytes.size)
        return DecodedAttachmentPage(metadata, end.takeIf { it < bytes.size }, bytes.copyOfRange(offset, end))
    }
}

internal class DecodedAttachmentPage(val attachment: MailAttachment, val nextOffset: Int?, val bytes: ByteArray)

/** A small RAM-only cache. Callers resolve and authenticate the current local source before each use. */
internal class AttachmentSnapshotCache(private val nowMillis: () -> Long = SystemClock::elapsedRealtime) {
    private class Entry(val snapshot: AttachmentSnapshot, val createdAt: Long)
    private val entries = LinkedHashMap<AttachmentSnapshotKey, Entry>(MAX_ENTRIES + 1, 0.75f, true)

    @Synchronized
    fun getOrLoad(key: AttachmentSnapshotKey, load: () -> AttachmentSnapshot): AttachmentSnapshot {
        val now = nowMillis()
        entries.entries.removeAll { (candidate, entry) ->
            val samePart = candidate.locator.message == key.locator.message && candidate.locator.index == key.locator.index
            now - entry.createdAt >= MAX_AGE_MILLIS || (samePart && candidate != key)
        }
        entries[key]?.let { return it.snapshot }
        if (entries.size >= MAX_ENTRIES) entries.remove(entries.keys.first())
        return load().also { entries[key] = Entry(it, now) }
    }

    private companion object {
        const val MAX_ENTRIES = 2
        const val MAX_AGE_MILLIS = 2 * 60 * 1000L
    }
}
