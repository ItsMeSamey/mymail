package app.smallthings.email.compat.html.cleaner

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.util.TreeMap
import java.util.TreeSet
import java.util.concurrent.atomic.AtomicLong

/** Writes and bookkeeping share a worker lock. Reads open immutable files independently. */
internal class ProjectionFiles(
    private val directory: File,
    initialLimit: Long,
    private val blockSize: Long,
    private val changed: () -> Unit,
) {
    data class Entry(val id: String, val bytes: Long)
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

    fun readWire(ownerEpoch: Long, address: ProjectionRecord.Address): ByteArray? =
        withWire(ownerEpoch, address) { input, size -> ByteArray(size).also(input::readFully) }

    fun hasWire(ownerEpoch: Long, address: ProjectionRecord.Address): Boolean =
        withWire(ownerEpoch, address, 8) { _, _ -> true } == true

    private fun <T> withWire(ownerEpoch: Long, address: ProjectionRecord.Address, buffer: Int = DEFAULT_BUFFER_SIZE,
                             read: (java.io.DataInputStream, Int) -> T): T? {
        if (!enabled || epoch != ownerEpoch) return null
        val path = file(address.fileName).takeIf { it.isFile } ?: file(address.fileName + AHEAD)
        return try {
            if (!Files.isRegularFile(path.toPath(), LinkOption.NOFOLLOW_LINKS) || path.length() !in 1L..ProjectionRecord.MAX_FILE.toLong()) return null
            path.inputStream().buffered(buffer).use { stream ->
                val input = java.io.DataInputStream(stream)
                val size = ProjectionRecord.wireLength(input)
                if (size == 0) null else read(input, size).takeIf { enabled && epoch == ownerEpoch }
            }
        } catch (_: IOException) { null }
    }

    @Synchronized fun attachWire(ownerEpoch: Long, address: ProjectionRecord.Address, wire: ByteArray, current: () -> Boolean): Boolean {
        if (ownerEpoch != epoch || !enabled || !current()) return false
        // Only augment an already verified record. Preserve its admission class and canonical member.
        val ahead = !file(address.fileName).isFile
        val path = file(address.fileName + if (ahead) AHEAD else "")
        return try {
            if (!Files.isRegularFile(path.toPath(), LinkOption.NOFOLLOW_LINKS) || path.length() !in 1L..ProjectionRecord.MAX_FILE.toLong()) return false
            val stored = path.readBytes()
            if (ProjectionRecord.decode(stored.inputStream(), address) == null) return false
            val prior = ProjectionRecord.wireLength(java.io.DataInputStream(stored.inputStream()))
            if (prior == wire.size && wire.indices.all { stored[8 + it] == wire[it] }) return false
            val base = if (prior > 0) stored.copyOfRange(8 + prior, stored.size) else stored
            val updated = ProjectionRecord.wrapWire(base, wire) ?: return false
            writeLocked(ownerEpoch, address, updated, ahead, preserveExisting = true, current = current)
        } catch (_: IOException) { false }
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

    @Synchronized fun write(ownerEpoch: Long, address: ProjectionRecord.Address, record: ByteArray, ahead: Boolean = false, current: () -> Boolean): Boolean =
        writeLocked(ownerEpoch, address, record, ahead, preserveExisting = false, current = current)

    private fun writeLocked(ownerEpoch: Long, address: ProjectionRecord.Address, record: ByteArray, ahead: Boolean,
                            preserveExisting: Boolean, current: () -> Boolean): Boolean {
        fun valid() = ownerEpoch == epoch && enabled && current()
        if (!valid() || record.size > ProjectionRecord.MAX_FILE || charge(record.size.toLong()) > limit) return false
        val temp = file(STAGING)
        try {
            load()
            if (!valid()) return false
            Files.createDirectories(directory.toPath())
            val name = if (ahead && address.fileName !in names) address.fileName + AHEAD else address.fileName
            if (preserveExisting) {
                val old = names[name] ?: return false
                if (charged - charge(old.bytes) + charge(record.size.toLong()) > limit) return false
            } else makeRoom(charge(record.size.toLong()), if (name in names) 0 else 1)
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
        if (after == null) indexed = false
        load()
        val tail = if (after == null) names else names.tailMap(after, false)
        return tail.values.asSequence()
            .filter { Files.isRegularFile(file(it.id).toPath(), LinkOption.NOFOLLOW_LINKS) }
            .take(size.coerceIn(0, 256)).map { Entry(it.id, file(it.id).length()) }.toList()
    }
    companion object {
        private val NAME = Regex("[0-9a-f]{64}-[0-9a-f]{64}-[0-9a-f]{64}(?:[.]ahead)?")
        private const val AHEAD = ".ahead"
        private const val STAGING = "pending"
        private const val MAX_ENTRIES = 16384
    }
}
