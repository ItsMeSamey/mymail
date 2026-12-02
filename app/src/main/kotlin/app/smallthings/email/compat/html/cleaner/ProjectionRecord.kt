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
    private const val MAX_MEMBER = MAX_UTF8 + HEADER + 4096
    private const val PORTABLE = 0x52435731
    const val MAX_WIRE = 96 * 1024 + 128
    const val MAX_FILE = 2 * MAX_MEMBER + 8
    private const val COMBINED = 0x52434e32
    private const val FORMAT = 1

    class Address(val fileName: String, val signature: ByteArray)

    fun accountPrefix(account: String): String = digest(account.length) { field(account) }.hex() + "-"
    fun folderPrefix(account: String, folder: Long): String = accountPrefix(account) + digest(0) { number(folder) }.hex() + "-"

    fun fileName(account: String, folder: Long, id: Long, uid: String): String =
        folderPrefix(account, folder) + digest(uid.length) { number(id); field(uid) }.hex()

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

    /** The canonical document is independent of the later selected window palette. */
    fun canonicalAddress(owner: ReaderHtmlCache.Message, root: Long, policy: HtmlDisplayPolicy,
                         sourceDigest: String, revision: Long): Address {
        val name = fileName(owner.account, owner.folder, owner.id, owner.uid)
        return Address(name, digest {
            field("sanitized-reader-sha256-v2")
            number(revision)
            field(name)
            number(root)
            field(policy.head)
            number(if (policy.generatedPrefix == null) 0 else 1)
            policy.generatedPrefix?.let(::field)
            number(policy.classes.size.toLong())
            policy.classes.forEach(::field)
            field(sourceDigest)
        })
    }

    fun combine(projected: ByteArray, canonical: ByteArray): ByteArray {
        val bytes = ByteArrayOutputStream(8 + projected.size + canonical.size)
        DataOutputStream(bytes).use {
            it.writeInt(COMBINED)
            it.writeInt(projected.size)
            it.write(projected)
            it.write(canonical)
        }
        return bytes.toByteArray()
    }

    private fun ByteArray.hex() = buildString(size * 2) {
        val digits = "0123456789abcdef"
        for (byte in this@hex) {
            val value = byte.toInt() and 255
            append(digits[value ushr 4])
            append(digits[value and 15])
        }
    }

    private class Digest(maxFieldLength: Int) {
        val hash: MessageDigest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(Math.max(4, Math.min(maxFieldLength, 4096)) * 2)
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
    private inline fun digest(maxFieldLength: Int = 4096, update: Digest.() -> Unit): ByteArray = Digest(maxFieldLength).run { update(); hash.digest() }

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

    // The unmodified legacy projection/canonical record follows the optional member.
    fun wrapWire(base: ByteArray, wire: ByteArray): ByteArray? {
        if (wire.size !in 1..MAX_WIRE || base.size > MAX_FILE - 8 - wire.size) return null
        return java.nio.ByteBuffer.allocate(8 + wire.size + base.size)
            .putInt(PORTABLE).putInt(wire.size).put(wire).put(base).array()
    }

    fun wireLength(input: DataInputStream): Int {
        if (input.readInt() != PORTABLE) return 0
        val n = input.readInt()
        if (n !in 1..MAX_WIRE) throw IOException("Invalid stored layout length")
        return n
    }

    fun decode(input: InputStream, address: Address, canonical: Boolean = false): ReaderHtmlCache.ProjectionResult? {
        val buffered = input.buffered()
        return try {
            buffered.mark(8)
            val header = DataInputStream(buffered)
            val wireBytes = wireLength(header)
            if (wireBytes != 0) {
                var left = wireBytes
                while (left > 0) {
                    val skipped = header.skipBytes(left)
                    if (skipped == 0) return null
                    left -= skipped
                }
                buffered.mark(8)
            } else buffered.reset()
            if (header.readInt() == COMBINED) {
                val projectedSize = header.readInt()
                if (projectedSize !in 1..MAX_MEMBER) return null
                // Keep each gzip stream independent, including its CRC and complete decoded length.
                if (canonical) {
                    var remaining = projectedSize.toLong()
                    while (remaining > 0) {
                        val skipped = header.skip(remaining)
                        if (skipped == 0L) return null
                        remaining -= skipped
                    }
                    decodeMember(header, address)
                } else {
                    val bytes = ByteArray(projectedSize).also(header::readFully)
                    decodeMember(bytes.inputStream(), address)
                }
            } else if (canonical) null else {
                buffered.reset()
                decodeMember(buffered, address)
            }
        } catch (_: IOException) { null }
    }

    private fun decodeMember(input: InputStream, address: Address): ReaderHtmlCache.ProjectionResult? {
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
