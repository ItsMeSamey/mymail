package app.smallthings.email.feature.mcp.backend

import android.content.ComponentCallbacks2
import android.content.res.Configuration
import android.os.SystemClock
import app.smallthings.email.backend.MailNativeLibrary
import java.nio.file.attribute.FileTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch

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

/** Fixed native SQL shape and positional binds; no caller value becomes SQL. */
internal object MailSearchPlan {
    private val plan = MailTextPages.searchPlan()
    private val minimum = plan[17].toInt()
    private val maximum = plan[18].toInt()
    private val queryBytes = plan[19].toLong()
    private val lookahead = plan[20].toInt()
    private val like = plan[21]

    fun admits(query: MailQuery, textBytes: Long): Boolean =
        query.limit in minimum..maximum && (query.beforeId == null || query.beforeId > 0) && textBytes <= queryBytes

    fun scope(query: MailQuery): Int =
        (if (query.folderId != null) 1 else 0) or (if (query.beforeId != null) 2 else 0) or
            (if (!query.text.isNullOrEmpty()) 4 else 0)

    fun condition(scope: Int): String = plan[scope]

    fun order(limit: Int): String = plan[16] + (limit + lookahead)

    fun arguments(scope: Int, query: MailQuery): Array<String> {
        val slots = plan[8 + scope]
        var pattern: String? = null
        return Array(slots.length) { index ->
            when (slots[index]) {
                'F' -> checkNotNull(query.folderId).toString()
                'B' -> checkNotNull(query.beforeId).toString()
                'T' -> pattern ?: literal(checkNotNull(query.text)).also { pattern = it }
                else -> error("Unknown mail search bind")
            }
        }
    }

    private fun literal(text: String): String = buildString(text.length + 2) {
        val escape = like[0]
        val wildcard = like[1]
        append(wildcard)
        for (unit in text) {
            if (unit in like) append(escape)
            append(unit)
        }
        append(wildcard)
    }
}

/** Offsets and limits count Unicode code points, never UTF-16 code units or UTF-8 bytes. */
internal object MailTextPages {
    data class Page(val text: String, val nextOffset: Int?)

    init { MailNativeLibrary.load() }

    @JvmStatic private external fun inspectV1(text: String, operation: Int, offset: Int, limit: Int): Long
    @JvmStatic private external fun searchPlanV1(): Array<String>
    @JvmStatic private external fun scalarV1(text: String, kind: Int): Long
    @JvmStatic private external fun decodeAttachmentV1(text: String): ByteArray?
    @JvmStatic private external fun encodeAttachmentV1(bytes: ByteArray): ByteArray

    enum class Wire { Hex64, Operation, Revision, Decimal, ContentType }
    fun wireNumber(text: String, kind: Wire): Long = scalarV1(text, kind.ordinal)
    fun fits(text: String, bytes: Int): Boolean = text.length <= bytes && inspectV1(text, 2, 0, 0) in 0L..bytes.toLong()
    fun decodeAttachment(text: String): ByteArray? = decodeAttachmentV1(text)
    fun encodeAttachment(bytes: ByteArray): ByteArray = encodeAttachmentV1(bytes)

    fun strictUtf8Size(text: String): Long = checked(inspectV1(text, 2, 0, 0))

    fun searchPlan(): Array<String> = searchPlanV1().also { check(it.size == 22) }


    fun page(text: String, offset: Int, limit: Int): Page {
        val receipt = checked(inspectV1(text, 1, offset, limit))
        val start = (receipt ushr 31).toInt() and Int.MAX_VALUE
        val end = receipt.toInt() and Int.MAX_VALUE
        return Page(text.substring(start, end), if ((receipt ushr 62) != 0L) offset + limit else null)
    }

    /** The complete page failed its wire budget; only a strict, advancing prefix is legal. */
    fun jsonPrefix(text: String, offset: Int, room: Int): Page {
        val receipt = checked(inspectV1(text, 3, offset, room))
        if (receipt == 0L) throw MailBackendException("result_too_large")
        val end = receipt.toInt()
        val next = (receipt ushr 32).toInt()
        check(end in 1 until text.length && next > offset)
        return Page(text.substring(0, end), next)
    }

    fun requireUnicode(text: String) {
        checked(inspectV1(text, 0, 0, 0))
    }

    fun utf8Size(text: String): Long {
        val size = inspectV1(text, 2, 0, 0)
        // This is a MIME size check, not the strict paging/authoring Unicode gate.
        return if (size == -1L) text.toByteArray(Charsets.UTF_8).size.toLong() else checked(size)
    }

    private fun checked(receipt: Long): Long {
        when (receipt) {
            -1L -> throw MailBackendException("invalid_unicode")
            -2L -> throw MailBackendException("invalid_page")
            -3L -> throw MailBackendException("invalid_offset")
        }
        check(receipt >= 0) { "Invalid native MIME text receipt" }
        return receipt
    }
}
