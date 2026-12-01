package app.smallthings.email.feature.mcp.backend

import android.content.ComponentCallbacks2
import android.content.res.Configuration
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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
    val size: Int get() = bytes.size

    fun page(offset: Int, limit: Int): DecodedAttachmentPage {
        if (offset !in 0..bytes.size) throw MailBackendException("invalid_attachment_offset")
        val end = minOf(offset + limit, bytes.size)
        return DecodedAttachmentPage(metadata, end.takeIf { it < bytes.size }, bytes.copyOfRange(offset, end))
    }
}

internal class DecodedAttachmentPage(val attachment: MailAttachment, val nextOffset: Int?, val bytes: ByteArray)

/** A small RAM-only cache. Callers resolve and authenticate the current local source before each use. */
internal class AttachmentSnapshotCache(
    private val scope: CoroutineScope? = null,
    private val nowMillis: () -> Long = SystemClock::elapsedRealtime,
) : ComponentCallbacks2 {
    private class Entry(val snapshot: AttachmentSnapshot, val createdAt: Long)
    private val entries = LinkedHashMap<AttachmentSnapshotKey, Entry>(MAX_ENTRIES + 1, 0.75f, true)
    private var generation = 0L
    private var expiry: Job? = null

    /** Serialize expensive loads, but let Android release cached pages without waiting for file IO. */
    @Synchronized
    fun getOrLoad(key: AttachmentSnapshotKey, load: () -> AttachmentSnapshot): AttachmentSnapshot {
        val started = nowMillis()
        val currentGeneration = synchronized(entries) {
            entries.entries.removeAll { (candidate, entry) ->
                val samePart = candidate.locator.message == key.locator.message && candidate.locator.index == key.locator.index
                started - entry.createdAt >= MAX_AGE_MILLIS || (samePart && candidate != key)
            }
            entries[key]?.let { return it.snapshot }
            if (entries.size >= MAX_ENTRIES) entries.remove(entries.keys.first())
            generation
        }
        val snapshot = load()
        synchronized(entries) {
            if (currentGeneration == generation && nowMillis() - started < MAX_AGE_MILLIS) {
                entries[key] = Entry(snapshot, started)
                scheduleExpiry(currentGeneration)
            }
        }
        return snapshot
    }

    /** One non-waking delay while the cache has entries. Reads do not extend their lifetime. */
    private fun scheduleExpiry(currentGeneration: Long) {
        if (expiry != null) return
        expiry = scope?.launch {
            while (true) {
                val remaining = synchronized(entries) {
                    if (generation != currentGeneration) return@launch
                    val now = nowMillis()
                    entries.values.removeAll { now - it.createdAt >= MAX_AGE_MILLIS }
                    val oldest = entries.values.minOfOrNull { it.createdAt }
                    if (oldest == null) {
                        expiry = null
                        return@launch
                    }
                    MAX_AGE_MILLIS - (now - oldest)
                }
                delay(remaining)
            }
        }
    }

    private fun clear() = synchronized(entries) {
        generation++
        entries.clear()
        expiry?.cancel()
        expiry = null
    }

    override fun onTrimMemory(level: Int) = clear()
    @Deprecated("Legacy Android memory callback")
    override fun onLowMemory() = clear()
    override fun onConfigurationChanged(newConfig: Configuration) = Unit

    internal val retainedBytes: Int get() = synchronized(entries) { entries.values.sumOf { it.snapshot.size } }

    private companion object {
        const val MAX_ENTRIES = 2
        const val MAX_AGE_MILLIS = 2 * 60 * 1000L
    }
}
