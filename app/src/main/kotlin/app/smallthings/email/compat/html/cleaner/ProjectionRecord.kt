package app.smallthings.email.compat.html.cleaner

import app.smallthings.email.backend.MailNativeLibrary
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** Disk record authorization and bounded, lossless encoding for one authored projection. */
internal object ProjectionRecord {
    init { MailNativeLibrary.load() }
    private external fun schemaV1(): IntArray
    private external fun frameV1(first: Int, second: Int, wire: Boolean, prefix: Long): IntArray?
    private external fun wireV1(prefix: Long): Int
    private external fun selectV1(prefix: Long, afterWire: Boolean, canonical: Boolean): Long
    private external fun headerV1(signature: ByteArray, span: Boolean, bytes: Int): ByteArray?
    private external fun inspectV1(header: ByteArray, signature: ByteArray): Int

    private val schema = schemaV1()
    private val FORMAT = schema[0]
    private val MAX_UNITS = schema[1]
    private val HEADER = schema[2]
    val MAX_WIRE = schema[3]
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

    fun combine(projected: ByteArray, canonical: ByteArray): ByteArray =
        checkNotNull(frame(projected, canonical, false, 0L))

    fun wrapWire(base: ByteArray, wire: ByteArray, replace: Boolean = false): ByteArray? {
        if (replace && base.size < Long.SIZE_BYTES) return null
        return frame(wire, base, true, if (replace) ByteBuffer.wrap(base).long else 0L)
    }

    private fun frame(first: ByteArray, second: ByteArray, wire: Boolean, prefix: Long): ByteArray? {
        val (tag, offset, size) = frameV1(first.size, second.size, wire, prefix) ?: return null
        if (offset > 0 && offset == 8 + first.size && ByteBuffer.wrap(second, 8, first.size) == ByteBuffer.wrap(first)) return null
        return ByteBuffer.allocate(size).putInt(tag).putInt(first.size).put(first)
            .put(second, offset, second.size - offset).array()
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

    fun wireLength(input: DataInputStream): Int =
        wireV1(input.readLong()).takeIf { it >= 0 } ?: throw IOException("Invalid stored layout length")

    fun decode(input: InputStream, address: Address, canonical: Boolean = false): ReaderHtmlCache.ProjectionResult? {
        val buffered = input.buffered()
        val stream = DataInputStream(buffered)
        fun prefix(afterWire: Boolean): Long {
            stream.mark(8)
            return selectV1(stream.readLong(), afterWire, canonical)
        }
        return try {
            // A negative step consumes the optional wire. Positive lanes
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
