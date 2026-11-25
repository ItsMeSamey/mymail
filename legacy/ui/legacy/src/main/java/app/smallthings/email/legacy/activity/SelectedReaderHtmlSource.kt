package app.smallthings.email.legacy.activity

import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.legacy.mail.internet.RawDataBody
import app.smallthings.email.legacy.mail.internet.SizeAware
import app.smallthings.email.legacy.mail.internet.charset
import app.smallthings.email.legacy.mailstore.BinaryMemoryBody
import app.smallthings.email.legacy.mailstore.FileBackedBody
import app.smallthings.email.legacy.mailstore.LocalMessage
import java.io.Closeable
import java.io.DataInputStream
import java.io.EOFException
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream

/** Owns an advisory source separate from the selected loader's mutable message. */
internal class SelectedReaderHtmlSource(
    val owner: ReaderHtmlCache.Message,
    private val input: InputStream,
    private val size: Int,
) : Closeable {
    fun readHtml(): String? {
        val bytes = ByteArray(size)
        val data = DataInputStream(input)
        try {
            data.readFully(bytes)
        } catch (_: EOFException) {
            return null
        }
        if (data.read() != -1) return null

        // The declared UTF-8 and identity transfer encoding require no MIME fixups.
        // The normal decoder applies format=flowed only to text/plain.
        val html = bytes.inputStream().reader(Charsets.UTF_8).use { it.readText() }
        return html.takeUnless { it.startsWith("-----BEGIN PGP ") }
    }

    override fun close() = input.close()

    companion object {
        fun open(message: LocalMessage, generation: Long): SelectedReaderHtmlSource? {
            val accountId = message.accountId ?: return null
            if (!message.isSet(Flag.X_DOWNLOADED_FULL) || message.isSet(Flag.DELETED) ||
                message.hasAttachments() || !message.isMimeType("text/html") ||
                message.disposition != null || !message.charset.equals("utf-8", ignoreCase = true)
            ) return null

            val body: RawDataBody = when (val loaded = message.body) {
                is BinaryMemoryBody -> loaded
                is FileBackedBody -> loaded
                else -> return null
            }
            if (!identityEncodings.any { it.equals(body.encoding, ignoreCase = true) }) return null
            val size = (body as SizeAware).size
            if (size !in 1L..ReaderHtmlCache.MAX_INPUT_CHARS.toLong()) return null
            val owner = ReaderHtmlCache.shared.messageAtGeneration(
                generation, accountId.toString(), message.folder.databaseId, message.databaseId, message.uid,
            ) ?: return null

            // The authoritative extractor hashes its own full source, including if storage
            // replaced the file before this advisory descriptor opened.
            val input = body.inputStream
            var leased = false
            try {
                if (input is FileInputStream && input.channel.size() != size) return null
                return SelectedReaderHtmlSource(owner, input, size.toInt()).also { leased = true }
            } finally {
                if (!leased) input.close()
            }
        }

        private val identityEncodings = listOf("7bit", "8bit", "binary")
    }
}

/** A selection can retire before its authoritative read or optional source is ready. */
internal class SelectedReaderPreparation : Closeable {
    @Volatile private var closed = false
    val isCurrent: Boolean get() = !closed
    private var pending: SelectedReaderHtmlSource? = null

    fun offer(source: SelectedReaderHtmlSource) {
        val accepted = synchronized(this) {
            if (closed || pending != null) {
                false
            } else {
                pending = source
                true
            }
        }
        if (!accepted) closeQuietly(source)
    }

    @Synchronized
    fun take(): SelectedReaderHtmlSource? = pending.also { pending = null }

    override fun close() {
        val source = synchronized(this) {
            closed = true
            pending.also { pending = null }
        }
        source?.let(::closeQuietly)
    }

    private fun closeQuietly(source: SelectedReaderHtmlSource) {
        try {
            source.close()
        } catch (_: IOException) {
            // Advisory cleanup cannot alter selected-message delivery.
        }
    }
}
