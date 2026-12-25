package app.smallthings.email.compat.html.cleaner

import app.smallthings.email.backend.MailNativeLibrary
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.TreeMap
import java.util.TreeSet
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** Optional app content inserted after sanitization only for explicitly admitted generated content. */
interface HtmlHeadPrefixProvider : HtmlHeadProvider {
    val headPrefixHtml: String
}

interface HtmlHeadProvider {
    val headHtml: String
}

internal data class HtmlDisplayPolicy(val head: String, val generatedPrefix: String?, val classes: List<String>) {
    val characters: Long = head.length.toLong() + (generatedPrefix?.length ?: 0) + classes.sumOf { it.length.toLong() }
}

class HtmlProcessor(
    private val customClasses: Set<String>,
    private val htmlHeadProvider: HtmlHeadProvider,
) {
    fun processForDisplay(html: String): String = processForDisplay(html, false, null)

    /** Only for content generated entirely from escaped plain text or trusted app-owned markup. */
    fun processGeneratedContentForDisplay(html: String): String = processForDisplay(html, true, null)

    fun processForDisplay(html: String, generatedContent: Boolean, owner: ReaderHtmlCache.Message?): String =
        processForDisplay(MessageHtmlSource(html), generatedContent, owner)

    fun processAuthoredForDisplay(source: MessageHtmlSource, owner: ReaderHtmlCache.Message?): String =
        processForDisplay(source, false, owner)

    private fun processForDisplay(source: MessageHtmlSource, generatedContent: Boolean, owner: ReaderHtmlCache.Message?): String {
        val policy = displayPolicy()
        fun render(): String = HtmlSanitizer.display(source.html, generatedContent, policy)
        return if (owner == null) render() else owner.cache.render(owner, source.html, policy, generatedContent, ::render)
    }

    /**
     * Best-effort preparation of authored HTML. The admission callback must be a lock-free lease check.
     * The selected reader still supplies the authoritative source and identity to [processForDisplay].
     */
    fun prepareReaderHtml(html: String, owner: ReaderHtmlCache.Message, isStillEligible: () -> Boolean): Boolean {
        return prepareReaderHtmlForDisplay(html, owner, isStillEligible) != null
    }

    fun prepareReaderHtmlForDisplay(
        html: String,
        owner: ReaderHtmlCache.Message,
        isStillEligible: () -> Boolean,
    ): String? {
        return prepareReaderDocumentForDisplay(html, false, owner, isStillEligible)
    }

    fun prepareReaderDocumentForDisplay(
        html: String,
        generated: Boolean,
        owner: ReaderHtmlCache.Message,
        isStillEligible: () -> Boolean,
    ): String? {
        if (html.length > ReaderHtmlCache.MAX_INPUT_CHARS || !isStillEligible()) return null
        val policy = displayPolicy()
        return owner.cache.prepareDocument(owner, html, policy, generated, isStillEligible) {
            HtmlSanitizer.display(html, generated, policy)
        }
    }

    fun passiveReaderDocumentForDisplay(
        html: String,
        generated: Boolean,
        owner: ReaderHtmlCache.Message,
        isStillEligible: () -> Boolean,
    ): String? {
        fun current() = isStillEligible() && owner.generation == owner.cache.currentGeneration()
        if (html.length > ReaderHtmlCache.MAX_INPUT_CHARS || !current()) return null
        val policy = displayPolicy()
        val cached = owner.cache.peekDocument(owner, html, policy, generated)
        if (!current()) return null
        val result = cached ?: HtmlSanitizer.display(html, generated, policy)
        if (!generated && owner.canonicalRoot > 0 && current()) {
            owner.canonicalAddress = RenderedMessageCache.canonicalAddress(owner, policy, html)
        }
        return result.takeIf { current() }
    }

    @JvmName("readerDisplayPolicy")
    internal fun displayPolicy(): HtmlDisplayPolicy = HtmlDisplayPolicy(
        htmlHeadProvider.headHtml,
        (htmlHeadProvider as? HtmlHeadPrefixProvider)?.headPrefixHtml,
        customClasses.toList(),
    )
}

/** Immutable input shared by the display, preview and attachment projections. */
class MessageHtmlSource(val html: String)

/** Only app-owned head markup and body classes cross separately from the untrusted source. */
internal object HtmlSanitizer {
    init { MailNativeLibrary.load() }

    external fun evidence(decoded: String, plain: Boolean): Int

    private external fun clean(
        html: String, generated: Boolean, prefix: String?, head: String, classes: Array<String>,
    ): String

    fun display(html: String, generated: Boolean, policy: HtmlDisplayPolicy): String =
        clean(html, generated, policy.generatedPrefix, policy.head, policy.classes.toTypedArray())
}

/** Writes and bookkeeping share a worker lock. Reads open immutable files independently. */
internal class ProjectionFiles(
    private val directory: File,
    initialLimit: Long,
    private val blockSize: Long,
    private val changed: () -> Unit,
) {
    data class Entry(val id: String, val bytes: Long, val removalHandle: String?)
    private data class Item(val id: String, val bytes: Long, val modified: Long)
    private val names = TreeMap<String, Item>()
    private val oldest = TreeSet(compareBy<Item> { it.modified }.thenBy { it.id })
    private var charged = 0L
    private var used = 0L
    private var indexed = false
    private val fence = AtomicLong()
    @Volatile private var limit = initialLimit
    val epoch: Long get() = fence.get()
    fun invalidate() = fence.incrementAndGet()
    val enabled get() = limit > 0
    val limitBytes get() = limit

    private fun charge(bytes: Long) = ((bytes + blockSize - 1) / blockSize).coerceAtLeast(1) * blockSize
    private fun file(id: String) = File(directory, id)

    fun read(ownerEpoch: Long, address: ProjectionRecord.Address, canonical: Boolean = false): ReaderHtmlCache.ProjectionResult? {
        if (!enabled || epoch != ownerEpoch || !directory.isDirectory) return null
        val record = file(address.fileName).takeIf { it.isFile } ?: file(address.fileName + AHEAD)
        return try {
            if (record.length() !in 1L..ProjectionRecord.MAX_FILE.toLong() ||
                !Files.isRegularFile(record.toPath(), LinkOption.NOFOLLOW_LINKS)) return null
            val decoded = record.inputStream().use { ProjectionRecord.decode(it, address, canonical) }
            decoded.takeIf { enabled && ownerEpoch == epoch }
        } catch (_: IOException) { null }
    }

    fun hasRecord(id: String): Boolean = enabled && (file(id).isFile || file(id + AHEAD).isFile)

    private fun add(item: Item) {
        names[item.id] = item
        oldest.add(item)
        used += item.bytes
        charged += charge(item.bytes)
    }
    private fun forget(item: Item) {
        names.remove(item.id)
        oldest.remove(item)
        used -= item.bytes
        charged -= charge(item.bytes)
    }
    private fun delete(item: Item) {
        Files.deleteIfExists(file(item.id).toPath())
        forget(item)
    }

    private fun load() {
        if (indexed) return
        names.clear()
        oldest.clear()
        used = 0
        charged = 0
        if (directory.isDirectory) {
            Files.newDirectoryStream(directory.toPath()).use { paths ->
                for (path in paths) {
                    val id = path.fileName.toString()
                    if (id == STAGING || !NAME.matches(id) || Files.isSymbolicLink(path)) {
                        Files.deleteIfExists(path)
                    } else if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                        add(Item(id, Files.size(path), Files.getLastModifiedTime(path).toMillis()))
                        if (names.size > MAX_ENTRIES) delete(oldest.first())
                    }
                }
            }
        }
        indexed = true
    }

    private fun makeRoom(extraBytes: Long, extraEntries: Int) {
        while (oldest.isNotEmpty() && (charged + extraBytes > limit || names.size + extraEntries > MAX_ENTRIES)) {
            delete(oldest.first())
        }
    }

    @Synchronized fun write(ownerEpoch: Long, address: ProjectionRecord.Address, record: ByteArray, ahead: Boolean = false, current: () -> Boolean): Boolean {
        fun valid() = ownerEpoch == epoch && enabled && current()
        if (!valid() || record.size > ProjectionRecord.MAX_FILE || charge(record.size.toLong()) > limit) return false
        val temp = file(STAGING)
        try {
            load()
            if (!valid()) return false
            Files.createDirectories(directory.toPath())
            val name = if (ahead && address.fileName !in names) address.fileName + AHEAD else address.fileName
            makeRoom(charge(record.size.toLong()), if (name in names) 0 else 1)
            if (!valid()) return false
            temp.writeBytes(record)
            if (!valid()) return false
            val target = file(name)
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            names[name]?.let(::forget)
            add(Item(name, record.size.toLong(), target.lastModified()))
            if (!ahead) names[address.fileName + AHEAD]?.let(::delete)
            return true
        } catch (_: IOException) {
            indexed = false
            return false
        } finally {
            if (temp.exists() && !temp.delete()) indexed = false
            changed()
        }
    }

    @Synchronized fun admitLimit(bytes: Long) {
        if (bytes != limit) trim(bytes)
    }

    @Synchronized fun trim(bytes: Long) {
        require(bytes >= 0)
        if (bytes != limit) invalidate()
        limit = bytes
        try {
            load()
            makeRoom(0, 0)
        } catch (_: IOException) { indexed = false }
        changed()
    }

    @Synchronized fun remove(prefix: String = "", keep: Set<String> = emptySet()) {
        try {
            load()
            val expired = names.tailMap(prefix).values.takeWhile { it.id.startsWith(prefix) }.filter { it.id !in keep }
            expired.forEach(::delete)
        } catch (failure: IOException) {
            indexed = false
            throw failure
        } finally {
            // A reader can already hold an open descriptor, or a writer can be waiting on this lock.
            invalidate()
            changed()
        }
    }

    @Synchronized fun retainAhead(prefix: String, keep: Set<String>) {
        load()
        val expired = names.tailMap(prefix).values.asSequence().takeWhile { it.id.startsWith(prefix) }
            .filter { it.id.endsWith(AHEAD) && it.id.removeSuffix(AHEAD) !in keep }.toList()
        expired.forEach(::delete)
        if (expired.isNotEmpty()) changed()
    }

    @Synchronized fun removeMissingAccounts(known: Set<String>) {
        var needsFence = true
        try {
            load()
            val missing = names.values.filter { it.id.substringBefore('-') + "-" !in known }
            needsFence = missing.isNotEmpty()
            missing.forEach(::delete)
        } catch (_: IOException) {
            indexed = false
        } finally {
            if (needsFence) invalidate()
        }
    }

    @Synchronized fun bytes(): Long {
        // Android's cache trimmer can unlink records behind the process-local index.
        indexed = false
        load()
        return used
    }
    @Synchronized fun page(after: String?, size: Int): List<Entry> {
        val count = size.coerceIn(0, 256)
        if (count == 0 || !Files.isDirectory(directory.toPath(), LinkOption.NOFOLLOW_LINKS)) return emptyList()
        val rows = TreeMap<String, Entry>()
        Files.newDirectoryStream(directory.toPath()).use { files ->
            for (path in files) {
                val id = path.fileName.toString()
                if (!NAME.matches(id) || (after != null && id <= after) ||
                    (rows.size == count && id >= rows.lastKey())) continue
                val attributes = attributes(id) ?: continue
                rows[id] = Entry(id, attributes.size(), handle(id, attributes))
                if (rows.size > count) rows.pollLastEntry()
            }
        }
        return rows.values.toList()
    }

    @Synchronized fun removeEntry(token: String): Boolean {
        val id = token.substringBefore(':')
        if (!NAME.matches(id) || token.length != id.length + 65 ||
            !Files.isDirectory(directory.toPath(), LinkOption.NOFOLLOW_LINKS)) return false
        val current = attributes(id) ?: return false
        if (handle(id, current) != token || !Files.deleteIfExists(file(id).toPath())) return false
        names[id]?.let(::forget)
        invalidate()
        changed()
        return true
    }

    private fun attributes(id: String): BasicFileAttributes? = try {
        Files.readAttributes(file(id).toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            .takeIf { it.isRegularFile }
    } catch (_: NoSuchFileException) {
        null
    }

    private fun handle(id: String, attributes: BasicFileAttributes): String? {
        val key = attributes.fileKey() ?: return null
        val identity = "$id/$key/${attributes.size()}/${attributes.lastModifiedTime()}"
        val digest = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray())
        return id + ":" + digest.joinToString("") { "%02x".format(it) }
    }
    companion object {
        private val NAME = Regex("[0-9a-f]{64}-[0-9a-f]{64}-[0-9a-f]{64}(?:[.]ahead)?")
        private const val AHEAD = ".ahead"
        private const val STAGING = "pending"
        private const val MAX_ENTRIES = 16384
    }
}

/** Disk record authorization and bounded, lossless encoding for one authored projection. */
internal object ProjectionRecord {
    init { MailNativeLibrary.load() }
    private external fun schemaV1(): IntArray
    private external fun frameV1(first: Int, second: Int, wire: Boolean, prefix: Long): IntArray?
    private external fun selectV1(prefix: Long, afterWire: Boolean, canonical: Boolean): Long
    private external fun headerV1(signature: ByteArray, span: Boolean, bytes: Int): ByteArray?
    private external fun inspectV1(header: ByteArray, signature: ByteArray): Int

    private val schema = schemaV1()
    private val FORMAT = schema[0]
    private val MAX_UNITS = schema[1]
    private val HEADER = schema[2]
    val MAX_FILE = schema[4]

    class Address(val fileName: String, val signature: ByteArray)

    fun accountPrefix(account: String): String = ReaderKeys.path(account)
    fun folderPrefix(account: String, folder: Long): String = ReaderKeys.path(account, folder)
    fun fileName(account: String, folder: Long, id: Long, uid: String): String =
        ReaderKeys.path(account, folder, id, uid)

    fun address(owner: ReaderHtmlCache.ProjectionOwner, style: ReaderHtmlCache.ProjectionStyle,
                source: String, installedRevision: Long): Address {
        val name = fileName(owner.account, owner.folder, owner.id, owner.uid)
        return Address(name, ReaderKeys.projected(name, FORMAT, installedRevision, owner, style, source))
    }

    /** The canonical document is independent of the later selected window palette. */
    fun canonicalAddress(owner: ReaderHtmlCache.Message, root: Long, policy: HtmlDisplayPolicy,
                         sourceDigest: String, revision: Long): Address {
        val name = fileName(owner.account, owner.folder, owner.id, owner.uid)
        return Address(name, ReaderKeys.canonical(name, revision, root, policy, sourceDigest))
    }

    fun combine(projected: ByteArray, canonical: ByteArray): ByteArray {
        val (tag, offset, size) = checkNotNull(frameV1(projected.size, canonical.size, false, 0L))
        return ByteBuffer.allocate(size).putInt(tag).putInt(projected.size).put(projected)
            .put(canonical, offset, canonical.size - offset).array()
    }

    fun encode(address: Address, result: ReaderHtmlCache.ProjectionResult): ByteArray? {
        if (result.html.length > MAX_UNITS) return null
        val text = try { result.html.encodeToByteArray(throwOnInvalidSequence = true) }
            catch (_: java.nio.charset.CharacterCodingException) { return null }
        val packed = ByteArrayOutputStream()
        GZIPOutputStream(packed).use { out ->
            out.write(headerV1(address.signature, result.tableRowSpan, text.size) ?: return null)
            out.write(text)
        }
        return packed.toByteArray().takeIf { it.size <= MAX_FILE }
    }

    fun decode(input: InputStream, address: Address, canonical: Boolean = false): ReaderHtmlCache.ProjectionResult? {
        val buffered = input.buffered()
        val stream = DataInputStream(buffered)
        fun prefix(afterWire: Boolean): Long {
            stream.mark(8)
            return selectV1(stream.readLong(), afterWire, canonical)
        }
        return try {
            // A negative step skips a legacy layout. Positive lanes
            // specify bytes to skip (high) or isolate before inflation (low).
            var step = prefix(false)
            if (step == Long.MIN_VALUE) return null
            if (step < 0) {
                if (stream.skipBytes((-step).toInt()) != (-step).toInt()) return null
                step = prefix(true)
                if (step < 0) return null
            }
            val skip = (step ushr 32).toInt()
            if (step == 0L) stream.reset()
            if (skip != 0 && stream.skipBytes(skip) != skip) return null
            val take = step.toInt()
            val member = if (take == 0) buffered else ByteArray(take).also(stream::readFully).inputStream()
            DataInputStream(GZIPInputStream(member.buffered()).buffered()).use { gzip ->
                val info = inspectV1(ByteArray(HEADER).also(gzip::readFully), address.signature)
                if (info < 0) return null
                val bytes = ByteArray(info ushr 1).also(gzip::readFully)
                if (gzip.read() != -1) return null
                val text = bytes.decodeToString(throwOnInvalidSequence = true)
                if (text.length > MAX_UNITS) return null
                ReaderHtmlCache.ProjectionResult(text, (info and 1) != 0)
            }
        } catch (_: IOException) { null }
    }
}

/** Worker evidence about the selected MIME body when its WebView still has zero height. */
enum class ReaderEmptyBody {
    UNKNOWN, EMPTY_PLAIN, EMPTY_HTML, REMOTE_IMAGES_ONLY, VISIBLE_PLAIN_TEXT;

    companion object {
        @JvmStatic
        fun classify(decoded: String, plain: Boolean): ReaderEmptyBody =
            when (HtmlSanitizer.evidence(decoded, plain)) {
                1 -> EMPTY_PLAIN
                2 -> EMPTY_HTML
                3 -> REMOTE_IMAGES_ONLY
                else -> UNKNOWN
            }

        @JvmStatic
        fun classify(source: MessageHtmlSource): ReaderEmptyBody = classify(source.html, false)
    }
}

/** Fresh platform SHA provider per call. Nothing is retained across account or cache generations. */
internal object ReaderKeys {
    init { MailNativeLibrary.load() }
    private fun sha() = MessageDigest.getInstance("SHA-256")

    fun path(account: String, folder: Long? = null, id: Long = 0, uid: String? = null) =
        pathV1(sha(), account, folder != null, folder ?: 0L, id, uid)

    fun content(source: String) = contentV1(sha(), source)

    fun projected(name: String, format: Int, revision: Long, owner: ReaderHtmlCache.ProjectionOwner,
                  style: ReaderHtmlCache.ProjectionStyle, source: String) =
        projectedV1(sha(), name, format, revision, owner.rootPart, owner.zoom, owner.fit, style.dark,
            style.original, style.background, style.ink, style.muted, style.link, style.quote, style.canvas, source)

    fun canonical(name: String, revision: Long, root: Long, policy: HtmlDisplayPolicy, sourceDigest: String) =
        canonicalV1(sha(), name, revision, root, policy.head, policy.generatedPrefix, policy.classes.toTypedArray(), sourceDigest)

    private external fun pathV1(sha: MessageDigest, account: String, hasFolder: Boolean, folder: Long,
                                id: Long, uid: String?): String
    private external fun contentV1(sha: MessageDigest, source: String): String
    private external fun projectedV1(sha: MessageDigest, name: String, format: Int, revision: Long, root: Long,
        zoom: Int, fit: Boolean, dark: Boolean, original: Boolean, background: Int, ink: Int, muted: Int, link: Int,
        quote: String, canvas: String, source: String): ByteArray
    private external fun canonicalV1(sha: MessageDigest, name: String, revision: Long, root: Long, head: String,
        prefix: String?, classes: Array<String>, sourceDigest: String): ByteArray
}
