package app.smallthings.email.legacy.view

import com.bumptech.glide.disklrucache.DiskLruCache
import java.io.Closeable
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.TreeMap

/** One application-process owner. Cache operations run on I/O workers only. */
internal class ReaderImageCache(
    private val directory: File,
    initialLimit: Long,
    private val onCommit: () -> Unit = {},
) : Closeable {
    class Image(val mimeType: String, val stream: InputStream)
    private val pending = File(directory, "pending")
    private val entries = File(directory, "entries")
    private var limit = initialLimit.also { require(it > HEADER) }
    private var reserved = 0L
    private val writes = mutableMapOf<String, Writer>()
    private val incomplete = mutableMapOf<File, Long>()
    private var closed = false
    private var initialized = false
    private var disk: DiskLruCache? = null

    private fun open(): DiskLruCache {
        if (closed) throw IOException("Image cache closed")
        if (!initialized) {
            if (!pending.isDirectory && !pending.mkdirs()) throw IOException("Image cache unavailable")
            val stale = pending.listFiles() ?: throw IOException("Image staging unavailable")
            stale.forEach { if (!it.delete() && it.exists()) throw IOException("Incomplete image cleanup") }
            initialized = true
        }
        return disk ?: DiskLruCache.open(entries, 1, limit).also { store ->
            store.flush()
            disk = store
        }
    }

    @Synchronized
    fun mayHaveEntries(): Boolean = try { open().size() > HEADER } catch (_: IOException) { false }

    @Synchronized
    fun contains(message: String, url: String): Boolean = try {
        open().get(key(message, url))?.let { it.length > HEADER && it.length == it.file.length() } == true
    } catch (_: IOException) {
        false
    }

    fun read(message: String, url: String, onInvalid: () -> Unit = {}): Image? {
        val key = key(message, url)
        return try {
            val (store, entry, file) = synchronized(this) {
                val store = open()
                val entry = store.get(key) ?: return null
                Triple(store, entry, FileInputStream(entry.file))
            }
            fun invalidate() {
                try {
                    file.close()
                    synchronized(this) {
                        if (disk === store && !store.isClosed) {
                            // Value.edit checks the sequence number so a fresh replacement stays intact.
                            entry.edit()?.let { editor -> editor.abort(); store.remove(key) }
                        }
                    }
                } finally {
                    onInvalid()
                }
            }
            try {
                val kind = file.read()
                if (kind !in TYPES.indices || entry.length <= HEADER || entry.length != file.channel.size()) {
                    throw IOException("Incomplete cached image")
                }
                val expected = ByteArray(32)
                DataInputStream(file).readFully(expected)
                val digest = MessageDigest.getInstance("SHA-256")
                val size = entry.length - HEADER
                val stream = object : InputStream() {
                    private var delivered = 0L
                    private var verified = false
                    @Volatile private var closedByReader = false
                    private val single = ByteArray(1)
                    override fun read(): Int = if (read(single, 0, 1) == -1) -1 else single[0].toInt() and 255
                    override fun read(buffer: ByteArray, offset: Int, count: Int): Int {
                        if (count == 0) return 0
                        if (verified) return -1
                        try {
                            val received = file.read(buffer, offset, count)
                            if (received == -1) throw IOException("Truncated cached image")
                            digest.update(buffer, offset, received)
                            delivered += received
                            if (delivered >= size) {
                                if (delivered != size || !MessageDigest.isEqual(expected, digest.digest())) {
                                    throw IOException("Invalid cached image")
                                }
                                verified = true
                            }
                            return received
                        } catch (error: IOException) {
                            // Retiring a response can close its descriptor during a read.
                            if (!closedByReader) invalidate()
                            throw error
                        }
                    }
                    override fun close() {
                        closedByReader = true
                        file.close()
                    }
                }
                Image(TYPES[kind], stream)
            } catch (_: IOException) {
                invalidate()
                null
            }
        } catch (_: IOException) {
            null
        }
    }

    /** Readers own the source stream. They stage bytes only while the corresponding document still owns its request. */
    @Synchronized
    fun writer(message: String, url: String, mime: String, length: Long?): Writer? {
        val kind = TYPES.indexOf(mime)
        val key = key(message, url)
        if (closed || kind < 0 || length != null && length !in 1..(limit - HEADER) || key in writes) return null
        var file: File? = null
        var output: RandomAccessFile? = null
        return try {
            if (!makeRoom(HEADER)) return null
            file = File.createTempFile("part-", ".tmp", pending)
            output = RandomAccessFile(file, "rw")
            output.write(kind)
            output.write(ByteArray(32))
            Writer(key, length, file, output).also { writes[key] = it; reserved += HEADER }
        } catch (_: IOException) {
            try { output?.close() } catch (_: IOException) { }
            file?.let { discardStage(it, 0) }
            null
        }
    }

    private fun discardStage(file: File, charge: Long) {
        if (file.delete() || !file.exists()) {
            reserved -= charge
        } else {
            val retained = maxOf(file.length(), charge)
            incomplete[file] = retained
            reserved += retained - charge
        }
    }

    private fun reapIncomplete() {
        val remaining = incomplete.iterator()
        while (remaining.hasNext()) {
            val (file, charge) = remaining.next()
            if (!file.delete() && file.exists()) throw IOException("Incomplete image cleanup")
            reserved -= charge
            remaining.remove()
        }
    }

    private fun makeRoom(bytes: Long): Boolean {
        if (incomplete.isNotEmpty()) reapIncomplete()
        val store = open()
        val remaining = limit - reserved - bytes
        if (remaining < 0) return false
        if (store.size() > remaining) {
            store.maxSize = remaining.coerceAtLeast(1)
            store.flush()
        }
        return true
    }

    inner class Writer internal constructor(
        private val key: String,
        private val length: Long?,
        private val file: File,
        private val output: RandomAccessFile,
    ) : Closeable {
        private val digest = MessageDigest.getInstance("SHA-256")
        private var received = 0L

        fun append(buffer: ByteArray, offset: Int, count: Int): Boolean = synchronized(this@ReaderImageCache) {
            if (writes[key] !== this) return false
            try {
                if (length != null && count > length - received || !makeRoom(count.toLong())) {
                    close()
                    return false
                }
                output.write(buffer, offset, count)
                digest.update(buffer, offset, count)
                received += count
                reserved += count
                true
            } catch (_: IOException) {
                close()
                false
            }
        }

        fun finish(current: () -> Boolean): Boolean = synchronized(this@ReaderImageCache) {
            if (writes[key] !== this) return false
            try {
                if (!current() || received == 0L || length != null && received != length) return false
                output.seek(1)
                output.write(digest.digest())
                output.close()
                val store = open()
                val editor = store.edit(key) ?: return false
                try {
                    if (!file.renameTo(editor.file)) return false
                    store.maxSize = limit - reserved + received + HEADER
                    editor.commit()
                    store.flush()
                    onCommit()
                    true
                } finally {
                    editor.abortUnlessCommitted()
                }
            } catch (_: IOException) {
                false
            } finally {
                close()
            }
        }

        override fun close() = synchronized(this@ReaderImageCache) {
            if (writes[key] === this) {
                writes.remove(key)
                try { output.close() } catch (_: IOException) { /* The incomplete entry is discarded. */ }
                discardStage(file, received + HEADER)
                val available = (limit - reserved).coerceAtLeast(1)
                disk?.let { if (!it.isClosed && it.maxSize != available) it.maxSize = available }
            }
        }
    }

    @Synchronized
    fun resize(bytes: Long) {
        require(bytes > HEADER)
        if (bytes == limit && disk != null && incomplete.isEmpty()) return
        if (bytes < limit) writes.values.toList().forEach { it.close() }
        val store = open()
        limit = bytes
        store.maxSize = (bytes - reserved).coerceAtLeast(1)
        store.flush()
        if (incomplete.isNotEmpty()) {
            reapIncomplete()
            store.maxSize = (bytes - reserved).coerceAtLeast(1)
        }
    }

    data class StoredEntry(
        val id: String,
        val key: String,
        val bytes: Long,
        val mimeType: String,
        val modifiedAtMillis: Long,
    )

    /** Lists committed values without marking them recently used in the eviction journal. */
    fun pageEntries(afterKey: String?, limit: Int): List<StoredEntry> {
        require(limit in 1..100 && (afterKey == null || CACHE_KEY.matches(afterKey)))
        if (!Files.isDirectory(entries.toPath(), LinkOption.NOFOLLOW_LINKS)) return emptyList()
        val page = TreeMap<String, StoredEntry>()
        Files.newDirectoryStream(entries.toPath(), "*.0").use { files ->
            for (file in files) {
                val key = file.fileName.toString().removeSuffix(".0")
                if (!CACHE_KEY.matches(key) || (afterKey != null && key <= afterKey)) continue
                if (page.size == limit && key >= page.lastKey()) continue
                val entry = storedEntry(key, file) ?: continue
                page[key] = entry
                if (page.size > limit) page.pollLastEntry()
            }
        }
        return page.values.toList()
    }

    @Synchronized
    fun removeEntry(id: String): Boolean {
        val key = id.substringBefore(':')
        if (!CACHE_KEY.matches(key) || key in writes || !entries.isDirectory) return false
        val store = open()
        val entry = store.get(key) ?: return false
        if (storedEntry(key, entry.file.toPath())?.id != id) return false
        return store.remove(key)
    }

    private fun storedEntry(key: String, path: Path): StoredEntry? {
        try {
            val attributes = Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            if (!attributes.isRegularFile || attributes.size() <= HEADER) return null
            // An inode alone can be reused after eviction. Bind the token to the stored content digest as well.
            val fileKey = attributes.fileKey() ?: android.system.Os.lstat(path.toString()).let { "${it.st_dev}:${it.st_ino}" }
            val digest = ByteArray(32)
            val kind = DataInputStream(Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)).use { input ->
                val kind = input.read()
                if (kind !in TYPES.indices) return null
                input.readFully(digest)
                kind
            }
            val stamp = "$fileKey/${attributes.lastModifiedTime()}/${attributes.size()}/$kind"
            val token = MessageDigest.getInstance("SHA-256").apply { update(stamp.toByteArray()) }.digest(digest)
            return StoredEntry("$key:${hex(token)}", key, attributes.size(), TYPES[kind], attributes.lastModifiedTime().toMillis())
        } catch (_: java.io.EOFException) {
            return null
        } catch (_: java.nio.file.NoSuchFileException) {
            return null
        }
    }

    @Synchronized
    fun clear() {
        writes.values.toList().forEach { it.close() }
        try { open().delete() } finally { disk = null }
        reapIncomplete()
    }

    @Synchronized
    override fun close() {
        closed = true
        writes.values.toList().forEach { it.close() }
        disk?.close()
        disk = null
    }
    companion object {
        private val CACHE_KEY = Regex("[0-9a-f]{64}")
        private const val HEADER = 33L
        private val TYPES = listOf("image/png", "image/jpeg", "image/gif", "image/webp", "image/avif")
        private fun key(message: String, url: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update(message.length.toString().toByteArray())
            digest.update(':'.code.toByte())
            digest.update(message.toByteArray())
            return hex(digest.digest(url.toByteArray()))
        }

        private fun hex(bytes: ByteArray) = buildString(bytes.size * 2) {
            for (byte in bytes) {
                val value = byte.toInt() and 255
                append("0123456789abcdef"[value ushr 4])
                append("0123456789abcdef"[value and 15])
            }
        }
    }
}
