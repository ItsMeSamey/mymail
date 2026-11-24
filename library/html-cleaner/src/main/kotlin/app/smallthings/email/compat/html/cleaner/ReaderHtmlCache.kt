package app.smallthings.email.compat.html.cleaner

import java.security.MessageDigest
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask

/** Process-memory cache of immutable sanitized reader documents. Never stores input, messages or attachments. */
class ReaderHtmlCache internal constructor(
    private val maxEntries: Int = 12,
    private val maxBytes: Int = 2 * 1024 * 1024,
) {
    private data class Identity(val account: String, val folder: Long, val id: Long, val uid: String)
    private data class Key(val identity: Identity, val digest: String, val generated: Boolean)
    private data class Entry(val html: String, val bytes: Long)
    private val entries = LinkedHashMap<Key, Entry>(16, .75f, true)
    private val preparing = mutableMapOf<Key, FutureTask<String>>()
    private var policy: HtmlDisplayPolicy? = null
    private var bytes = 0L
    private var generation = 0L

    class Message internal constructor(
        internal val cache: ReaderHtmlCache,
        internal val generation: Long,
        internal val account: String,
        internal val folder: Long,
        internal val id: Long,
        internal val uid: String,
    )

    /** Capture before the first account or database lookup, including the selected-tap read. */
    @Synchronized
    fun currentGeneration(): Long = generation

    internal fun message(account: String, folder: Long, id: Long, uid: String?): Message? =
        messageAtGeneration(currentGeneration(), account, folder, id, uid)

    @Synchronized
    fun messageAtGeneration(expected: Long, account: String, folder: Long, id: Long, uid: String?): Message? {
        if (expected != generation) return null
        if (account.isEmpty() || account.length > 256 || uid.isNullOrEmpty() || uid.length > 1024 || folder <= 0 || id <= 0) return null
        return Message(this, generation, account, folder, id, uid)
    }

    internal fun render(owner: Message, input: String, display: HtmlDisplayPolicy, generated: Boolean, render: () -> String): String {
        if (input.length > MAX_INPUT_CHARS || display.characters > maxBytes / 4) {
            synchronized(this) {
                if (owner.generation == generation && policy != null && policy != display) {
                    discardDocuments()
                    policy = null
                }
            }
            return render()
        }
        val key = Key(Identity(owner.account, owner.folder, owner.id, owner.uid), contentDigest(input), generated)
        val task = synchronized(this) {
            if (generation != owner.generation) return@synchronized null
            if (policy != display) {
                discardDocuments()
                policy = display
            }
            entries[key]?.let { return it.html }
            preparing[key] ?: if (preparing.size >= maxEntries) null else FutureTask { render() }.also { preparing[key] = it }
        } ?: return render()
        // Only the first worker runs the sanitizer. A selected message can take a task ahead of speculation.
        task.run()
        try {
            val html = task.get()
            synchronized(this) {
                if (preparing[key] === task) {
                    preparing.remove(key)
                    val weight = 256L + 2L * (html.length.toLong() + owner.account.length + owner.uid.length + key.digest.length)
                    val documentBudget = maxBytes - 2L * display.characters
                    if (weight <= documentBudget) {
                        entries[key] = Entry(html, weight)
                        bytes += weight
                        while (entries.size > maxEntries || bytes > documentBudget) {
                            val eldest = entries.entries.iterator()
                            bytes -= eldest.next().value.bytes
                            eldest.remove()
                        }
                    }
                }
            }
            return html
        } catch (failure: ExecutionException) {
            throw failure.cause ?: failure
        } finally {
            if (task.isDone) synchronized(this) {
                if (preparing[key] === task) preparing.remove(key)
            }
        }
    }

    @Synchronized
    fun removeAccount(account: String) {
        generation++
        preparing.clear()
        val iterator = entries.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.key.identity.account == account) {
                bytes -= entry.value.bytes
                iterator.remove()
            }
        }
    }

    @Synchronized
    fun clear() {
        generation++
        discardDocuments()
        policy = null
    }

    private fun discardDocuments() {
        entries.clear()
        preparing.clear()
        bytes = 0
    }

    private fun contentDigest(input: String): String {
        // Hash exact UTF-16 code units, including unmatched surrogates, without holding another full source copy.
        val hash = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(minOf(8192, input.length * 2))
        var offset = 0
        while (offset < input.length) {
            val count = minOf(buffer.size / 2, input.length - offset)
            for (index in 0 until count) {
                val code = input[offset + index].code
                buffer[index * 2] = (code ushr 8).toByte()
                buffer[index * 2 + 1] = code.toByte()
            }
            hash.update(buffer, 0, count * 2)
            offset += count
        }
        val digest = hash.digest()
        return buildString(2 * digest.size) {
            for (byte in digest) {
                val unsigned = byte.toInt() and 0xff
                append(HEX[unsigned ushr 4])
                append(HEX[unsigned and 15])
            }
        }
    }

    companion object {
        @JvmField val shared = ReaderHtmlCache()
        private const val HEX = "0123456789abcdef"
        private const val MAX_INPUT_CHARS = 256 * 1024
    }
}
