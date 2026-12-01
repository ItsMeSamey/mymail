package app.smallthings.email.feature.mcp.storage

import android.util.AtomicFile
import android.system.Os
import android.system.OsConstants
import app.smallthings.email.feature.mcp.protocol.McpJson
import java.io.File
import java.io.IOException
import java.security.MessageDigest

internal class McpStorageException : IOException("Agent access storage unavailable")

/** Used only beneath Context.noBackupFilesDir. No fallback to imported/general preferences. */
internal class DurableJsonFile(
    file: File,
    private val maxBytes: Int,
    private val maxNodes: Int,
) {
    private val atomic = AtomicFile(file)
    private val directory = file.parentFile ?: throw McpStorageException()
    private var unavailable = false

    fun read(): Map<String, Any?>? {
        if (unavailable) throw McpStorageException()
        try {
            ensureDirectory()
            if (!atomic.baseFile.exists() && !File(atomic.baseFile.path + ".bak").exists()) return null
            return atomic.openRead().use { input ->
                if (input.channel.size() > maxBytes) throw McpStorageException()
                val bytes = input.readBytes()
                if (bytes.size > maxBytes) throw McpStorageException()
                val envelope = McpJson.parseObject(bytes.toString(Charsets.UTF_8), maxBytes, maxNodes)
                if (envelope.keys != setOf("format", "sha256", "payload") ||
                    envelope["format"]?.toString() != "1") throw McpStorageException()
                @Suppress("UNCHECKED_CAST")
                val payload = envelope["payload"] as? Map<String, Any?> ?: throw McpStorageException()
                val expected = envelope["sha256"] as? String ?: throw McpStorageException()
                val actual = sha256(McpJson.encode(payload, canonical = true).toByteArray(Charsets.UTF_8))
                if (expected != actual) throw McpStorageException()
                payload
            }
        } catch (_: Exception) {
            unavailable = true
            throw McpStorageException()
        }
    }

    private fun syncDirectory(path: File) {
        val fd = Os.open(path.path, OsConstants.O_RDONLY or OsConstants.O_CLOEXEC, 0)
        try {
            // O_DIRECTORY is not part of the public Android SDK; verify the opened descriptor instead.
            if (!OsConstants.S_ISDIR(Os.fstat(fd).st_mode)) throw McpStorageException()
            Os.fsync(fd)
        } finally {
            Os.close(fd)
        }
    }

    private fun ensureDirectory() {
        if (directory.isDirectory) return
        val missing = mutableListOf<File>()
        var cursor: File? = directory
        while (cursor != null && !cursor.exists()) {
            missing += cursor
            cursor = cursor.parentFile
        }
        if (!directory.mkdirs() && !directory.isDirectory) throw McpStorageException()
        // Persist every newly created directory entry before acknowledging authority or work.
        for (created in missing.asReversed()) created.parentFile?.let(::syncDirectory)
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    fun write(value: Map<String, Any?>) {
        if (unavailable) throw McpStorageException()
        var stream: java.io.FileOutputStream? = null
        try {
            val payload = McpJson.encode(value, canonical = true).toByteArray(Charsets.UTF_8)
            val envelope = mapOf("format" to 1, "sha256" to sha256(payload), "payload" to value)
            val bytes = McpJson.encode(envelope, canonical = true).toByteArray(Charsets.UTF_8)
            if (bytes.size > maxBytes) throw McpStorageException()
            ensureDirectory()
            stream = atomic.startWrite()
            stream.write(bytes)
            stream.fd.sync()
            atomic.finishWrite(stream)
            stream = null
            syncDirectory(directory)
            // AtomicFile may log a failed rename instead of throwing. Verify the committed bytes.
            val expected = MessageDigest.getInstance("SHA-256").digest(bytes)
            val digest = MessageDigest.getInstance("SHA-256")
            var count = 0L
            atomic.openRead().use { input ->
                val buffer = ByteArray(32 * 1024)
                while (true) {
                    val length = input.read(buffer)
                    if (length < 0) break
                    count += length
                    if (count > maxBytes) throw McpStorageException()
                    digest.update(buffer, 0, length)
                }
            }
            if (count != bytes.size.toLong() || !MessageDigest.isEqual(expected, digest.digest())) {
                throw McpStorageException()
            }
        } catch (_: Exception) {
            stream?.let { runCatching { atomic.failWrite(it) } }
            unavailable = true
            throw McpStorageException()
        }
    }
}
