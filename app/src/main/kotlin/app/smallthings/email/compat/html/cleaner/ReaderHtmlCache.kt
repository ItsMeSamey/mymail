package app.smallthings.email.compat.html.cleaner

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
    private class Preparation(val display: HtmlDisplayPolicy, render: () -> String) {
        val task = FutureTask { render() }
        // The cache monitor protects both participant counts.
        var speculationActive = false
        var authoritativeUsers = 0

        fun awaitResult(): String = try {
            task.get()
        } catch (failure: ExecutionException) {
            throw failure.cause ?: failure
        }
    }

    private val entries = LinkedHashMap<Key, Entry>(16, .75f, true)
    private val preparing = mutableMapOf<Key, Preparation>()
    private var policy: HtmlDisplayPolicy? = null
    private var bytes = 0L
    @Volatile private var generation = 0L

    /** Ephemeral only. Database reopening, account removal and application trim invalidate this generation. */
    @Volatile private var projectionEpoch = 1L
    private var selectedProjection: StoredProjection? = null
    private fun fitsSelectedBudget(total: Long): Boolean {
        val display = policy ?: return false
        return total <= 672 * 1024L && bytes + total <= maxBytes - 2L * display.characters
    }

    private fun selectedEntry(owner: ProjectionOwner, source: String) = entries.entries.firstOrNull {
        val id = it.key.identity
        !it.key.generated && it.value.html === source && id.account == owner.account &&
            id.folder == owner.folder && id.id == owner.id && id.uid == owner.uid
    }

    @Synchronized internal fun ownsSelectedSource(owner: ProjectionOwner, source: String): Boolean =
        owner.epoch == projectionEpoch && selectedEntry(owner, source) != null

    internal data class ProjectionOwner(
        val epoch: Long, val account: String, val folder: Long, val id: Long, val uid: String, val rootPart: Long,
        val zoom: Int, val fit: Boolean,
    )
    internal data class ProjectionStyle(
        val dark: Boolean, val original: Boolean, val background: Int, val ink: Int, val muted: Int,
        val link: Int, val quote: String, val canvas: String,
    )
    internal data class ProjectionResult(val html: String, val tableRowSpan: Boolean)
    private class StoredProjection(
        val key: Key, val owner: ProjectionOwner, val style: ProjectionStyle, val result: ProjectionResult,
        val bytes: Long,
    )

    fun currentProjectionEpoch(): Long = projectionEpoch

    @Volatile internal var onProjectionInvalidated: (() -> Unit)? = null

    @Synchronized fun invalidateSelectedProjection() {
        projectionEpoch++
        onProjectionInvalidated?.invoke()
        selectedProjection = null
    }

    @Synchronized internal fun forgetSelectedProjection(owner: ProjectionOwner) {
        if (selectedProjection?.owner == owner) selectedProjection = null
    }

    /** Reading a derivative also requires the current authoritative sanitizer entry for these exact source bytes. */
    @Synchronized internal fun selectedResult(owner: ProjectionOwner, style: ProjectionStyle, source: String): ProjectionResult? {
        if (owner.epoch != projectionEpoch) return null
        val stored = selectedProjection?.takeIf { it.owner == owner && it.style == style } ?: return null
        return stored.result.takeIf { entries.entries.any { it.key == stored.key && it.value.html === source } }
    }

    /** A committed selected pane may retain the completed pure result under its existing sanitizer entry. */
    @Synchronized internal fun rememberSelectedResult(
        owner: ProjectionOwner, style: ProjectionStyle, source: String, result: ProjectionResult,
    ) {
        if (owner.epoch != projectionEpoch || selectedProjection?.result === result ||
            source.length !in SELECTED_PROJECTION_MIN..SELECTED_PROJECTION_MAX ||
            result.html.length > SELECTED_PROJECTION_OUTPUT_MAX) return
        val entry = selectedEntry(owner, source) ?: return
        val retained = 512L + 2L * (result.html.length + style.quote.length + style.canvas.length +
            owner.account.length + owner.uid.length)
        if (!fitsSelectedBudget(retained)) return
        selectedProjection = StoredProjection(entry.key, owner, style, result, retained)
    }

    internal val selectedProjectionBytes: Long
        @Synchronized get() = selectedProjection?.bytes ?: 0L

    class Message internal constructor(
        internal val cache: ReaderHtmlCache,
        internal val generation: Long,
        internal val account: String,
        internal val folder: Long,
        internal val id: Long,
        internal val uid: String,
        internal val qaObserver: ((String) -> Unit)? = null,
        internal val preparationCurrent: (() -> Boolean)? = null,
    ) {
        internal var canonicalRoot = 0L
        internal var canonicalAddress: ProjectionRecord.Address? = null
        fun authorizeCanonicalRoot(root: Long): Message =
            Message(cache, generation, account, folder, id, uid, qaObserver, preparationCurrent).also { it.canonicalRoot = root }

        /** Associate fixed phase receipts with this extraction, without exposing its cache identity. */
        fun withQaObserver(observer: (String) -> Unit): Message =
            Message(cache, generation, account, folder, id, uid, observer, preparationCurrent)

        internal fun forSelectedPreparation(isCurrent: () -> Boolean): Message =
            Message(cache, generation, account, folder, id, uid, qaObserver, isCurrent)
    }

    /** Capture before the first account or database lookup, including the selected-tap read. */
    fun currentGeneration(): Long = generation

    internal fun message(account: String, folder: Long, id: Long, uid: String?): Message? =
        messageAtGeneration(currentGeneration(), account, folder, id, uid)

    @Synchronized
    fun messageAtGeneration(expected: Long, account: String, folder: Long, id: Long, uid: String?): Message? {
        if (expected != generation) return null
        if (account.isEmpty() || account.length > 256 || uid.isNullOrEmpty() || uid.length > 1024 || folder <= 0 || id <= 0) return null
        return Message(this, generation, account, folder, id, uid)
    }

    /** Passive hits leave selected retention order intact and do not join an in-flight render. */
    internal fun peekDocument(owner: Message, input: String, display: HtmlDisplayPolicy, generated: Boolean): String? {
        if (input.length > MAX_INPUT_CHARS) return null
        val identity = Identity(owner.account, owner.folder, owner.id, owner.uid)
        synchronized(this) {
            if (owner.cache !== this || owner.generation != generation || policy != display ||
                entries.keys.none { it.identity == identity && it.generated == generated }
            ) return null
        }
        val key = Key(identity, contentDigest(input), generated)
        return synchronized(this) {
            if (owner.generation != generation || policy != display) null
            else entries.entries.firstOrNull { it.key == key }?.value?.html
        }
    }

    internal fun render(owner: Message, input: String, display: HtmlDisplayPolicy, generated: Boolean, render: () -> String): String {
        owner.preparationCurrent?.let { current ->
            prepareDocument(owner, input, display, generated, current, render)?.let { return it }
            // An advisory sanitizer may be busy on the same body or on a different display policy.
            // The selected worker can finish this small, local document without joining that task.
            fun usable() = owner.cache === this && owner.generation == generation && current()
            if (input.length <= MAX_SELECTED_FALLBACK_CHARS && usable()) {
                owner.qaObserver?.invoke("selected-decode-independent")
                val html = render()
                if (usable()) return html
            }
            throw java.util.concurrent.CancellationException("Selected reader preparation unavailable")
        }
        val observe = owner.qaObserver
        if (input.length > MAX_INPUT_CHARS || display.characters > maxBytes / 4) {
            synchronized(this) {
                if (owner.generation == generation && policy != null && policy != display) {
                    discardDocuments()
                    policy = null
                }
            }
            observe?.invoke("cache-bypass-size")
            return render()
        }
        observe?.invoke("cache-digest-start")
        val key = contentKey(owner, input, generated)
        observe?.invoke("cache-digest-end")
        var cached: String? = null
        var joined = false
        val preparation = synchronized(this) {
            if (generation != owner.generation) return@synchronized null
            if (policy != display) {
                if (policy == null) {
                    // Cold selection can share compatible work for this message and its neighbors.
                    preparing.entries.removeAll { it.value.display != display }
                    if (key !in preparing && preparing.isNotEmpty() && preparing.size >= maxEntries) {
                        preparing.remove(preparing.keys.first())
                    }
                } else {
                    if (this === shared) RenderedMessageCache.invalidateDisplayPolicy()
                    discardDocuments()
                }
                policy = display
            }
            entries[key]?.let {
                if (observe == null) return it.html
                cached = it.html
                return@synchronized null
            }
            val queued = preparing[key]
            val selected = queued ?: startPreparation(key, display) {
                val restored = if (!generated && owner.canonicalRoot > 0) {
                    RenderedMessageCache.readCanonical(owner, display, input, key.digest)
                } else null
                restored ?: render()
            } ?: return@synchronized null
            joined = queued != null
            selected.authoritativeUsers++
            selected
        }
        cached?.let {
            observe?.invoke("cache-hit")
            return it
        }
        if (preparation == null) {
            observe?.invoke("cache-bypass-unavailable")
            return render()
        }
        // Only the first worker runs the sanitizer. A selected message can take a task ahead of speculation.
        try {
            if (observe != null) observe(if (joined) "cache-join-preparation" else "cache-new-preparation")
            observe?.invoke("cache-task-start")
            preparation.task.run()
            observe?.invoke("cache-task-return")
            if (observe != null && !preparation.task.isDone) observe("cache-wait-running-task")
            val html = preparation.awaitResult()
            observe?.invoke("cache-result")
            synchronized(this) {
                if (preparing[key] === preparation) storeDocument(key, display, html)
            }
            return html
        } finally {
            synchronized(this) {
                preparation.authoritativeUsers--
                releasePreparationIfUnused(key, preparation)
            }
        }
    }

    /** True only when this exact document is available for an authoritative render at return. */
    internal fun prepare(
        owner: Message,
        input: String,
        display: HtmlDisplayPolicy,
        isStillEligible: () -> Boolean,
        render: () -> String,
    ): Boolean = prepareDocument(owner, input, display, false, isStillEligible, render) != null

    internal fun prepareDocument(
        owner: Message,
        input: String,
        display: HtmlDisplayPolicy,
        generated: Boolean,
        isStillEligible: () -> Boolean,
        render: () -> String,
    ): String? {
        if (input.length > MAX_INPUT_CHARS || display.characters > maxBytes / 4) return null
        synchronized(this) {
            if (!canPrepare(owner, display, isStillEligible)) return null
        }
        val key = contentKey(owner, input, generated)
        val preparation = synchronized(this) {
            if (!canPrepare(owner, display, isStillEligible)) return null
            entries[key]?.let { return it.html }
            if (preparing.containsKey(key)) return null
            startPreparation(key, display) {
                val canonical = if (!generated && owner.canonicalRoot > 0) {
                    RenderedMessageCache.readCanonical(owner, display, input, key.digest)
                } else null
                canonical ?: render()
            }?.also { it.speculationActive = true }
        } ?: return null

        try {
            synchronized(this) {
                if (preparing[key] !== preparation || !canPrepare(owner, display, isStillEligible)) return null
            }
            preparation.task.run()
            // A selected reader may already be running this task. Speculation does not wait for it.
            if (!preparation.task.isDone) return null
            val html = preparation.awaitResult()
            return synchronized(this) {
                if (!canPrepare(owner, display, isStillEligible)) return@synchronized null
                if (preparing[key] === preparation) storeDocument(key, display, html)
                entries[key]?.html
            }
        } finally {
            synchronized(this) {
                preparation.speculationActive = false
                releasePreparationIfUnused(key, preparation)
            }
        }
    }

    private fun canPrepare(owner: Message, display: HtmlDisplayPolicy, isStillEligible: () -> Boolean): Boolean =
        owner.cache === this && owner.generation == generation && (policy == null || policy == display) && isStillEligible()

    private fun contentKey(owner: Message, input: String, generated: Boolean): Key =
        Key(Identity(owner.account, owner.folder, owner.id, owner.uid), contentDigest(input), generated)

    private fun startPreparation(key: Key, display: HtmlDisplayPolicy, render: () -> String): Preparation? =
        if (preparing.size >= maxEntries) null else Preparation(display, render).also { preparing[key] = it }

    private fun releasePreparationIfUnused(key: Key, preparation: Preparation) {
        if (!preparation.speculationActive && preparation.authoritativeUsers == 0 && preparing[key] === preparation) {
            preparing.remove(key)
        }
    }

    private fun storeDocument(key: Key, display: HtmlDisplayPolicy, html: String) {
        preparing.remove(key)
        val weight = 256L + 2L * (html.length.toLong() + key.identity.account.length + key.identity.uid.length + key.digest.length)
        val documentBudget = maxBytes - 2L * display.characters
        if (weight > documentBudget) return
        if (policy == null) {
            // A speculative render can establish the first policy only when storing a document.
            policy = display
            preparing.entries.removeAll { it.value.display != display }
        }
        entries[key] = Entry(html, weight)
        bytes += weight
        selectedProjection?.let {
            if (it.key == key || bytes + it.bytes > documentBudget) selectedProjection = null
        }
        while (entries.size > maxEntries || bytes > documentBudget) {
            val eldest = entries.entries.iterator()
            val removed = eldest.next()
            bytes -= removed.value.bytes
            if (selectedProjection?.key == removed.key) selectedProjection = null
            eldest.remove()
        }
    }

    @Synchronized
    fun removeAccount(account: String) {
        generation++
        invalidateSelectedProjection()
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
        if (policy == null) invalidateSelectedProjection()
        discardDocuments()
        policy = null
    }

    private fun discardDocuments() {
        if (policy != null) invalidateSelectedProjection() else selectedProjection = null
        entries.clear()
        preparing.clear()
        bytes = 0
    }

    internal fun contentDigest(input: String): String = ReaderKeys.content(input)

    companion object {
        @JvmField val shared = ReaderHtmlCache()
        private const val MAX_SELECTED_FALLBACK_CHARS = 16 * 1024
        internal const val SELECTED_PROJECTION_MIN = 16 * 1024 + 1
        internal const val SELECTED_PROJECTION_MAX = 192 * 1024
        internal const val SELECTED_PROJECTION_OUTPUT_MAX = 320 * 1024
        const val MAX_INPUT_CHARS = 256 * 1024
    }
}
