package app.smallthings.email.compat.html.cleaner

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** Disk record authorization and bounded, lossless encoding for one authored projection. */
internal object ProjectionRecord {
    private const val MAX_UTF8 = 3 * ReaderHtmlCache.SELECTED_PROJECTION_OUTPUT_MAX
    private const val HEADER = 4 + 32 + 1 + 4
    const val MAX_FILE = MAX_UTF8 + HEADER + 4096
    private const val FORMAT = 1

    class Address(val fileName: String, val signature: ByteArray)

    fun accountPrefix(account: String): String = digest { field(account) }.hex() + "-"
    fun folderPrefix(account: String, folder: Long): String = accountPrefix(account) + digest { number(folder) }.hex() + "-"

    fun fileName(account: String, folder: Long, id: Long, uid: String): String =
        folderPrefix(account, folder) + digest { number(id); field(uid) }.hex()

    fun address(owner: ReaderHtmlCache.ProjectionOwner, style: ReaderHtmlCache.ProjectionStyle,
                source: String, installedRevision: Long): Address {
        val name = fileName(owner.account, owner.folder, owner.id, owner.uid)
        val signature = digest {
            number(FORMAT.toLong())
            number(installedRevision)
            field(name)
            number(owner.rootPart)
            number(owner.zoom.toLong())
            number(if (owner.fit) 1 else 0)
            number(if (style.dark) 1 else 0)
            number(if (style.original) 1 else 0)
            number(style.background.toLong())
            number(style.ink.toLong())
            number(style.muted.toLong())
            number(style.link.toLong())
            field(style.quote)
            field(style.canvas)
            field(source)
        }
        return Address(name, signature)
    }

    private fun ByteArray.hex() = buildString(size * 2) {
        val digits = "0123456789abcdef"
        for (byte in this@hex) {
            val value = byte.toInt() and 255
            append(digits[value ushr 4])
            append(digits[value and 15])
        }
    }

    private class Digest {
        val hash: MessageDigest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(8192)
        fun number(value: Long) {
            for (i in 0..7) buffer[i] = (value ushr (56 - i * 8)).toByte()
            hash.update(buffer, 0, 8)
        }
        fun field(value: String) {
            number(value.length.toLong())
            var index = 0
            while (index < value.length) {
                val chunk = minOf(buffer.size / 2, value.length - index)
                for (i in 0 until chunk) {
                    val code = value[index + i].code
                    buffer[2 * i] = (code ushr 8).toByte()
                    buffer[2 * i + 1] = code.toByte()
                }
                hash.update(buffer, 0, 2 * chunk)
                index += chunk
            }
        }
    }
    private inline fun digest(update: Digest.() -> Unit): ByteArray = Digest().run { update(); hash.digest() }

    fun encode(address: Address, result: ReaderHtmlCache.ProjectionResult): ByteArray? {
        if (result.html.length > ReaderHtmlCache.SELECTED_PROJECTION_OUTPUT_MAX) return null
        val text = try { result.html.encodeToByteArray(throwOnInvalidSequence = true) }
            catch (_: java.nio.charset.CharacterCodingException) { return null }
        val packed = ByteArrayOutputStream()
        DataOutputStream(GZIPOutputStream(packed)).use { out ->
            out.writeInt(FORMAT)
            out.write(address.signature)
            out.writeBoolean(result.tableRowSpan)
            out.writeInt(text.size)
            out.write(text)
        }
        return packed.toByteArray().takeIf { it.size <= MAX_FILE }
    }

    fun decode(input: InputStream, address: Address): ReaderHtmlCache.ProjectionResult? {
        return try {
            DataInputStream(GZIPInputStream(input.buffered()).buffered()).use { stream ->
                if (stream.readInt() != FORMAT) return null
                val signature = ByteArray(32).also(stream::readFully)
                if (!MessageDigest.isEqual(address.signature, signature)) return null
                val span = stream.readBoolean()
                val size = stream.readInt()
                if (size !in 0..MAX_UTF8) return null
                val bytes = ByteArray(size).also(stream::readFully)
                if (stream.read() != -1) return null
                val text = bytes.decodeToString(throwOnInvalidSequence = true)
                if (text.length > ReaderHtmlCache.SELECTED_PROJECTION_OUTPUT_MAX) return null
                ReaderHtmlCache.ProjectionResult(text, span)
            }
        } catch (_: IOException) { null }
    }
}
