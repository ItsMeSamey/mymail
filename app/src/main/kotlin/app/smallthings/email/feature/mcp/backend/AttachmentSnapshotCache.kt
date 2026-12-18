package app.smallthings.email.feature.mcp.backend

import android.content.ComponentCallbacks2
import android.content.res.Configuration
import android.os.SystemClock
import app.smallthings.email.backend.MailNativeLibrary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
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
    private class Entry(val key: AttachmentSnapshotKey, val snapshot: AttachmentSnapshot, val createdAt: Long)
    private val slots = Any()
    private var older: Entry? = null
    private var newer: Entry? = null
    private var generation = 0L
    private var expiry: Job? = null

    /** Serialize expensive loads, but let Android release cached pages without waiting for file IO. */
    @Synchronized
    fun getOrLoad(key: AttachmentSnapshotKey, load: () -> AttachmentSnapshot): AttachmentSnapshot {
        val started = nowMillis()
        // Load the immutable table outside the slot monitor. A hit allocates
        // nothing and never crosses JNI or schedules new work.
        val plan = AttachmentSnapshotPolicy
        val currentGeneration = synchronized(slots) {
            val a = older
            val b = newer
            val action = plan.lookup(state(a, key, started, plan.age), state(b, key, started, plan.age))
            retain(action, a, b)
            when ((action ushr 2) and 3) {
                1 -> return checkNotNull(a).snapshot
                2 -> return checkNotNull(b).snapshot
            }
            generation
        }
        val snapshot = load()
        val startExpiry = synchronized(slots) {
            val fresh = currentGeneration == generation && nowMillis() - started < plan.age
            if (!plan.admit(currentGeneration == generation, fresh)) return@synchronized null
            val a = older
            val b = newer
            val action = plan.publish(observation(a, key), observation(b, key))
            if (action and 16 != 0) return@synchronized null
            val previous = if (action and 1 != 0) a else if (action and 2 != 0) b else null
            val entry = Entry(key, snapshot, started)
            older = previous ?: entry
            newer = if (previous != null) entry else null
            prepareExpiry(currentGeneration)
        }
        startExpiry?.start()
        return snapshot
    }

    private fun samePart(candidate: AttachmentSnapshotKey, key: AttachmentSnapshotKey): Boolean =
        candidate.locator.message == key.locator.message && candidate.locator.index == key.locator.index

    private fun observation(entry: Entry?, key: AttachmentSnapshotKey): Int =
        if (entry == null) 0 else if (!samePart(entry.key, key)) 1 else if (entry.key == key) 2 else 3

    private fun state(entry: Entry?, key: AttachmentSnapshotKey, now: Long, age: Long): Int {
        if (entry == null) return 0
        val same = samePart(entry.key, key)
        if (now - entry.createdAt >= age) return 0
        return if (!same) 1 else if (entry.key == key) 2 else 3
    }

    private fun retain(action: Int, a: Entry?, b: Entry?) {
        val keptA = if (action and 1 != 0) a else null
        val keptB = if (action and 2 != 0) b else null
        if (action and 16 != 0) {
            older = keptB
            newer = keptA
        } else {
            older = keptA ?: keptB
            newer = if (keptA != null) keptB else null
        }
    }

    /** One non-waking delay while the cache has entries. Reads do not extend their lifetime. */
    private fun prepareExpiry(currentGeneration: Long): Job? {
        if (expiry != null) return null
        val job = scope?.launch(start = CoroutineStart.LAZY) {
            val mine = coroutineContext.job
            val plan = AttachmentSnapshotPolicy
            while (true) {
                val remaining = synchronized(slots) {
                    if (generation != currentGeneration || expiry !== mine) return@launch
                    val now = nowMillis()
                    if (generation != currentGeneration || expiry !== mine) return@launch
                    val a = older
                    val b = newer
                    val action = plan.expiry(
                        a != null && now - a.createdAt < plan.age,
                        b != null && now - b.createdAt < plan.age,
                        a != null && b != null && a.createdAt <= b.createdAt,
                    )
                    retain(action, a, b)
                    val oldest = when ((action ushr 2) and 3) {
                        1 -> a
                        2 -> b
                        else -> null
                    }
                    if (oldest == null) {
                        expiry = null
                        return@launch
                    }
                    plan.age - (now - oldest.createdAt)
                }
                delay(remaining)
            }
        }
        expiry = job
        return job
    }

    private fun clear() {
        val cancelled = synchronized(slots) {
            generation++
            older = null
            newer = null
            expiry.also { expiry = null }
        }
        cancelled?.cancel()
    }

    override fun onTrimMemory(level: Int) = clear()
    @Deprecated("Legacy Android memory callback")
    override fun onLowMemory() = clear()
    override fun onConfigurationChanged(newConfig: Configuration) = Unit

    internal val retainedBytes: Int get() = synchronized(slots) { (older?.snapshot?.size ?: 0) + (newer?.snapshot?.size ?: 0) }
}

private object AttachmentSnapshotPolicy {
    @JvmStatic private external fun planV1(): ByteArray

    private val table = run {
        MailNativeLibrary.load()
        planV1().also { check(it.size == 48) }
    }
    val age = (entry(0) or (entry(1) shl 8) or (entry(2) shl 16) or (entry(3) shl 24)).toLong()

    fun lookup(older: Int, newer: Int) = entry(4 + older + (newer shl 2))
    fun publish(older: Int, newer: Int) = entry(20 + older + (newer shl 2))
    fun expiry(older: Boolean, newer: Boolean, firstDeadline: Boolean) =
        entry(36 + bit(older, 1) + bit(newer, 2) + bit(firstDeadline, 4))
    fun admit(current: Boolean, fresh: Boolean) = entry(44 + bit(current, 1) + bit(fresh, 2)) != 0

    private fun entry(index: Int) = table[index].toInt() and 255
    private fun bit(value: Boolean, mask: Int) = if (value) mask else 0
}
