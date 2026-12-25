package app.smallthings.email.legacy.mail.filter

import app.smallthings.email.backend.SmtpStatusBackend
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale
import org.apache.commons.io.IOUtils

open class EOLConvertingOutputStream(sink: OutputStream?) : FilterOutputStream(sink) {
    private var lastByte = 0
    private var ignoreLf = false

    @Throws(IOException::class)
    override fun write(b: Int) {
        if (b == '\n'.code && ignoreLf) {
            ignoreLf = false
            return
        }
        if (b == '\n'.code && lastByte != '\r'.code) {
            writeByte('\r'.code)
        } else if (b != '\n'.code && lastByte == '\r'.code) {
            writeByte('\n'.code)
        }
        writeByte(b)
        ignoreLf = false
    }

    @Throws(IOException::class)
    override fun flush() {
        completeCrLf()
        super.flush()
    }

    @Throws(IOException::class)
    open fun endWithCrLfAndFlush() {
        completeCrLf()
        if (lastByte != '\n'.code) {
            writeByte('\r'.code)
            writeByte('\n'.code)
        }
        super.flush()
    }

    private fun completeCrLf() {
        if (lastByte == '\r'.code) {
            writeByte('\n'.code)
            // A following LF belongs to the line ending completed by this flush.
            ignoreLf = true
        }
    }

    private fun writeByte(b: Int) {
        super.write(b)
        lastByte = b
    }
}

/**
 * A filtering InputStream that stops allowing reads after the given length has been read. This
 * is used to allow a client to read directly from an underlying protocol stream without reading
 * past where the protocol handler intended the client to read.
 */
class FixedLengthInputStream(
    private val inputStream: InputStream,
    private val length: Int,
) : InputStream() {
    private var numberOfBytesRead = 0

    // The parser uses this exact remaining count to enforce callback consumption.
    @Throws(IOException::class)
    override fun available(): Int {
        return remainingBytes()
    }

    @Throws(IOException::class)
    override fun read(): Int {
        if (remainingBytes() == 0) {
            return -1
        }

        val byte = inputStream.read()
        if (byte != -1) {
            numberOfBytesRead++
        }

        return byte
    }

    @Throws(IOException::class)
    override fun read(b: ByteArray, offset: Int, length: Int): Int {
        if (offset < 0 || length < 0 || offset > b.size - length) throw IndexOutOfBoundsException()
        if (length == 0) return 0
        if (remainingBytes() == 0) {
            return -1
        }

        val byte = inputStream.read(b, offset, length.coerceAtMost(remainingBytes()))
        if (byte != -1) {
            numberOfBytesRead += byte
        }

        return byte
    }

    @Throws(IOException::class)
    override fun read(b: ByteArray): Int {
        return read(b, 0, b.size)
    }

    @Throws(IOException::class)
    override fun skip(n: Long): Long {
        if (n <= 0 || remainingBytes() == 0) return 0
        val numberOfSkippedBytes = inputStream.skip(n.coerceAtMost(remainingBytes().toLong()))
        if (numberOfSkippedBytes > 0) {
            numberOfBytesRead += numberOfSkippedBytes.toInt()
        }

        return numberOfSkippedBytes
    }

    @Throws(IOException::class)
    fun skipRemaining() {
        IOUtils.skipFully(this, remainingBytes().toLong())
    }

    private fun remainingBytes(): Int {
        return length - numberOfBytesRead
    }

    override fun toString(): String {
        return String.format(Locale.ROOT, "FixedLengthInputStream(in=%s, length=%d)", inputStream.toString(), length)
    }
}

/*
 * Copyright 2018 The K-9 Dog Walkers
 * Copyright 2001-2004 The Apache Software Foundation.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

/**
 * This code was copied from the Apache Commons project.
 * The unnecessary parts have been left out.
 */
object Hex {
    private val LOWER_CASE = charArrayOf('0', '1', '2', '3', '4', '5', '6', '7', '8', '9', 'a', 'b', 'c', 'd', 'e', 'f')

    /**
     * Converts an array of bytes into an array of characters representing the hexadecimal values of each byte in order.
     * The returned array will be double the length of the passed array, as it takes two characters to represent any
     * given byte.
     *
     * @param data a byte[] to convert to Hex characters
     * @return A String containing lower-case hexadecimal characters
     */
    @JvmStatic
    fun encodeHex(data: ByteArray): String {
        val l = data.size
        val out = CharArray(l shl 1)

        // two characters form the hex value.
        var i = 0
        var j = 0
        while (i < l) {
            out[j++] = LOWER_CASE[data[i].toInt() shr 4 and 0x0F]
            out[j++] = LOWER_CASE[data[i].toInt() and 0x0F]
            i++
        }

        return String(out)
    }
}

/** Single-reader transport window. IMAP lends the same bounded buffer to the Rust lexer. */
class PeekableInputStream @JvmOverloads constructor(
    private val source: InputStream,
    capacity: Int = 1,
) : FilterInputStream(source) {
    val window = ByteArray(capacity.also { require(it in 1..4096) })
    var position = 0
        private set
    private var end = 0

    @Throws(IOException::class)
    fun buffered(): Int = fillWindow(window.size)

    /** Bound read-ahead on a shared window without dropping bytes already received. */
    @Throws(IOException::class)
    fun buffered(maxRead: Int): Int {
        require(maxRead > 0)
        return fillWindow(minOf(window.size, maxRead))
    }

    private fun fillWindow(count: Int): Int {
        if (position == end) {
            val n = source.read(window, 0, count)
            if (n < 0) return 0
            if (n == 0) throw IOException("Empty transport read")
            position = 0
            end = n
        }
        return end - position
    }

    fun consume(count: Int) {
        require(count in 0..(end - position))
        position += count
    }

    @Throws(IOException::class)
    fun peek(): Int = if (buffered() == 0) -1 else window[position].toInt() and 255

    @Throws(IOException::class)
    override fun read(): Int = if (buffered() == 0) -1 else window[position++].toInt() and 255

    @Throws(IOException::class)
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (offset < 0 || length < 0 || offset > buffer.size - length) throw IndexOutOfBoundsException()
        if (length == 0) return 0
        if (position == end) return source.read(buffer, offset, length)
        val n = minOf(end - position, length)
        window.copyInto(buffer, offset, position, position + n)
        position += n
        // Don't block waiting for bytes after an already buffered response.
        if (n == length || source.available() == 0) return n
        return n + source.read(buffer, offset + n, length - n).coerceAtLeast(0)
    }

    @Throws(IOException::class)
    override fun read(buffer: ByteArray): Int = read(buffer, 0, buffer.size)

    @Throws(IOException::class)
    override fun skip(n: Long): Long {
        if (n <= 0) return 0
        val cached = minOf(n, (end - position).toLong())
        position += cached.toInt()
        return if (cached == n) n else cached + source.skip(n - cached)
    }

    @Throws(IOException::class)
    override fun available(): Int = minOf(Int.MAX_VALUE.toLong(), source.available().toLong() + (end - position)).toInt()

    override fun markSupported() = false

    override fun mark(readlimit: Int) = Unit

    @Throws(IOException::class)
    override fun reset(): Unit = throw IOException("mark/reset unsupported")
}

/** One wire-ready block per sink write. Only the transport sends the terminating dot. */
internal class SmtpBodyOutputStream(sink: OutputStream) : FilterOutputStream(sink) {
    private val frame = ByteArray(LINE + 3 * (LINE + BLOCK) + 4)
    private var cursor = 0
    private var count = 0

    override fun write(b: Int) {
        if (count < 0) throw IOException("SMTP body write failed")
        frame[LINE + count] = b.toByte()
        count++
        if (count == BLOCK) drain(CHUNK)
    }

    override fun write(buffer: ByteArray, offset: Int, length: Int) {
        if (offset < 0 || length < 0 || offset > buffer.size - length) throw IndexOutOfBoundsException()
        if (count < 0) throw IOException("SMTP body write failed")
        var pos = offset
        val end = offset + length
        while (pos < end) {
            val take = minOf(BLOCK - count, end - pos)
            buffer.copyInto(frame, LINE + count, pos, pos + take)
            pos += take
            count += take
            if (count == BLOCK) drain(CHUNK)
        }
    }

    override fun flush() {
        drain(FLUSH)
    }

    fun finish() {
        drain(FINISH)
    }

    private fun drain(mode: Int) {
        if (count < 0) throw IOException("SMTP body write failed")
        val input = count
        count = -1 // Never replay a failed or partial write.
        val result = SmtpStatusBackend.bodyV2(frame, input, cursor, mode)
        val size = result.toInt()
        if (size !in 0..(frame.size - LINE)) throw IOException("Unable to encode SMTP body")
        cursor = (result ushr 32).toInt()
        if (size > 0) out.write(frame, LINE, size)
        if (mode != CHUNK) out.flush()
        count = 0
    }

    private companion object {
        const val LINE = 998
        const val BLOCK = 2048
        const val CHUNK = 0
        const val FLUSH = 1
        const val FINISH = 2
    }
}
